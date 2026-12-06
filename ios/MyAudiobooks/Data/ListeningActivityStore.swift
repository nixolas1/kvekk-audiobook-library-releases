import Foundation
import Observation

struct ListeningActivitySession: Codable, Identifiable, Equatable {
    let id: UUID
    let bookID: String
    var title: String
    let startedAt: Date
    var endedAt: Date
    var seconds: Double
}
@MainActor @Observable final class ListeningActivityStore {
    private struct Ledger: Codable { var trackingSince: Date; var enabled: Bool; var sessions: [ListeningActivitySession] }
    private(set) var sessions: [ListeningActivitySession] = []
    private(set) var trackingSince: Date
    private(set) var enabled = true
    private(set) var errorMessage: String?
    @ObservationIgnored private let file: URL
    @ObservationIgnored private var dirty = false
    @ObservationIgnored private var unreadableLedger = false
    static let retention: TimeInterval = 365 * 86400
    init(defaults: UserDefaults = .standard, root: URL? = nil, now: Date = Date()) {
        let key = "listening.activity.scope.v1"
        let scope = defaults.string(forKey: key).flatMap(UUID.init(uuidString:)) ?? UUID()
        defaults.set(scope.uuidString, forKey: key)
        file = (root ?? URL.applicationSupportDirectory.appending(path: "ListeningActivity").appending(path: scope.uuidString)).appending(path: "activity.json")
        trackingSince = now
        if FileManager.default.fileExists(atPath: file.path) {
            do {
                let bytes = try Data(contentsOf: file)
                guard bytes.count <= 8 * 1024 * 1024 else { throw CocoaError(.fileReadCorruptFile) }
                let value = try JSONDecoder().decode(Ledger.self, from: bytes)
                guard value.sessions.count <= 20000, value.sessions.allSatisfy({ $0.seconds.isFinite && $0.seconds > 0 && $0.endedAt >= $0.startedAt }) else { throw CocoaError(.fileReadCorruptFile) }
                trackingSince = value.trackingSince; enabled = value.enabled; sessions = value.sessions
            } catch { unreadableLedger = true; errorMessage = "Listening activity couldn’t be opened. Existing data was kept. Clear activity to start again." }
        }
        prune(now: now)
    }
    func record(bookID: String, title: String, seconds: TimeInterval, endingAt now: Date) {
        guard enabled, errorMessage == nil, seconds.isFinite, seconds > 0, seconds <= 15 else { return }
        prune(now: now)
        var start = now.addingTimeInterval(-seconds)
        while start < now {
            let nextDay = Calendar.current.date(byAdding: .day, value: 1, to: Calendar.current.startOfDay(for: start)) ?? now
            let end = min(now, nextDay)
            let duration = end.timeIntervalSince(start)
            if let index = sessions.indices.last, sessions[index].bookID == bookID,
               end >= sessions[index].endedAt, start.timeIntervalSince(sessions[index].endedAt) <= 30,
               Calendar.current.isDate(sessions[index].startedAt, inSameDayAs: start) {
                sessions[index].endedAt = end; sessions[index].seconds += duration; sessions[index].title = title
            } else {
                sessions.append(.init(id: UUID(), bookID: bookID, title: title, startedAt: start, endedAt: end, seconds: duration))
            }
            start = end
        }
        if sessions.count > 20000 { sessions.removeFirst(sessions.count - 20000) }
        dirty = true
    }
    func setEnabled(_ value: Bool) { enabled = value; dirty = true; flush() }
    func clear(now: Date = Date()) { sessions = []; trackingSince = now; unreadableLedger = false; errorMessage = nil; dirty = true; flush() }
    func prune(now: Date) {
        let count = sessions.count; sessions.removeAll { $0.endedAt < now.addingTimeInterval(-Self.retention) }
        if sessions.count != count { dirty = true }
    }
    func flush() {
        guard dirty, !unreadableLedger else { return }
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            let data = try JSONEncoder().encode(Ledger(trackingSince: trackingSince, enabled: enabled, sessions: sessions))
            try data.write(to: file, options: .atomic)
            dirty = false; errorMessage = nil
        } catch { errorMessage = "Listening activity couldn’t be saved. Try again." }
    }
    func seconds(since date: Date) -> Double {
        sessions.reduce(0) { total, session in
            guard session.endedAt > date else { return total }
            let span = session.endedAt.timeIntervalSince(session.startedAt)
            let fraction = span > 0 ? min(1, session.endedAt.timeIntervalSince(max(date, session.startedAt)) / span) : 0
            return total + session.seconds * fraction
        }
    }
}
