import Foundation
import UserNotifications
import CryptoKit

enum ReleaseNotificationAuthorization: Sendable, Equatable { case notDetermined, allowed, denied }
struct ReleaseNotificationRequest: Sendable, Equatable {
    let id: String
    let entryKey: String
    let event: String
    let workEvent: String
    let title: String
    let fireDate: Date
}
protocol ReleaseNotificationScheduling: Sendable {
    func authorization() async -> ReleaseNotificationAuthorization
    func requestPermission() async throws -> Bool
    func replace(_ requests: [ReleaseNotificationRequest]) async throws
    func deliveredEvents() async -> Set<String>
}
protocol ReleaseNotificationCenterServing: Sendable {
    func authorization() async -> ReleaseNotificationAuthorization
    func requestPermission() async throws -> Bool
    func pendingIDs() async -> [String]
    func add(_ request: ReleaseNotificationRequest) async throws
    func remove(_ identifiers: [String]) async
    func deliveredEvents() async -> Set<String>
}
private actor NativeReleaseNotificationCenter: ReleaseNotificationCenterServing {
    private let center = UNUserNotificationCenter.current()
    func authorization() async -> ReleaseNotificationAuthorization {
        switch await center.notificationSettings().authorizationStatus {
        case .authorized, .provisional, .ephemeral: return .allowed
        case .notDetermined: return .notDetermined
        default: return .denied
        }
    }
    func requestPermission() async throws -> Bool { try await center.requestAuthorization(options: [.alert, .sound]) }
    func pendingIDs() async -> [String] { await center.pendingNotificationRequests().map(\.identifier) }
    func remove(_ identifiers: [String]) async { center.removePendingNotificationRequests(withIdentifiers: identifiers) }
    func add(_ request: ReleaseNotificationRequest) async throws {
        let content = UNMutableNotificationContent()
        content.title = "Audiobook Release"
        content.body = request.title + " is scheduled for today. Check its recording and listening sources."
        content.sound = .default
        content.userInfo = ["kvekkReleaseKey": request.entryKey, "kvekkReleaseEvent": request.event, "kvekkReleaseWorkEvent": request.workEvent]
        let components = ReleaseDay.localCalendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: request.fireDate)
        try await center.add(UNNotificationRequest(identifier: request.id, content: content, trigger: UNCalendarNotificationTrigger(dateMatching: components, repeats: false)))
    }
    func deliveredEvents() async -> Set<String> {
        let notifications = await center.deliveredNotifications()
        return Set(notifications.flatMap { notification in
            [notification.request.content.userInfo["kvekkReleaseEvent"] as? String, notification.request.content.userInfo["kvekkReleaseWorkEvent"] as? String].compactMap { $0 }
        })
    }
}
actor ReleaseNotificationScheduler: ReleaseNotificationScheduling {
    private let center: any ReleaseNotificationCenterServing
    private var generation = UUID()
    private var desired: [ReleaseNotificationRequest] = []
    private var worker: Task<Void, Error>?
    init(center: (any ReleaseNotificationCenterServing)? = nil) { self.center = center ?? NativeReleaseNotificationCenter() }
    func authorization() async -> ReleaseNotificationAuthorization { await center.authorization() }
    func requestPermission() async throws -> Bool { try await center.requestPermission() }
    func replace(_ requests: [ReleaseNotificationRequest]) async throws {
        try Task.checkCancellation()
        desired = Array(requests.prefix(60)); generation = UUID()
        if let worker { return try await worker.value }
        let worker = Task { try await self.drain() }
        self.worker = worker
        try await worker.value
    }
    private func drain() async throws {
        defer { worker = nil }
        while true {
            let token = generation, requests = desired
            let old = await center.pendingIDs()
            await center.remove(old.filter { $0.hasPrefix("kvekk.release.") })
            if generation != token { continue }
            for request in requests {
                guard generation == token else { break }
                do { try await center.add(request) }
                catch { if generation == token { throw error } }
            }
            // Awaited old adds have now settled. A newer desired snapshot gets another
            // complete reconciliation, removing even an add that finished after disable.
            if generation == token { return }
        }
    }
    func deliveredEvents() async -> Set<String> { await center.deliveredEvents() }
    nonisolated static func requests(state: ReleaseAgendaState, now: Date, calendar: Calendar = ReleaseDay.localCalendar) -> [ReleaseNotificationRequest] {
        let today = ReleaseDay.today(now, calendar: calendar)
        var seen = Set<String>()
        return state.entries.compactMap { entry in
            guard state.reminders.contains(entry.key), !state.hidden.contains(entry.key),
                  !state.delivered.contains(entry.event), !state.delivered.contains(entry.workEvent),
                  state.accepted[entry.workEvent].map({ $0 > now }) ?? true,
                  let day = entry.day, day >= today, seen.insert(entry.workEvent).inserted,
                  let date = day.date(calendar: calendar, hour: 10) else { return nil }
            let fire = date > now ? date : now.addingTimeInterval(1)
            let hash = SHA256.hash(data: Data(entry.workEvent.utf8)).map { String(format: "%02x", $0) }.joined()
            return ReleaseNotificationRequest(id: "kvekk.release." + hash, entryKey: entry.key, event: entry.event, workEvent: entry.workEvent, title: entry.book.title, fireDate: fire)
        }.sorted { $0.fireDate != $1.fireDate ? $0.fireDate < $1.fireDate : $0.id < $1.id }
    }
}
