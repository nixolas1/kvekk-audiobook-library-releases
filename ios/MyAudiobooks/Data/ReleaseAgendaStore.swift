import Foundation
import Observation

@MainActor @Observable final class ReleaseAgendaStore {
    private(set) var state: ReleaseAgendaState
    private(set) var error: String?
    private(set) var permissionDenied = false
    private(set) var pendingRoute: String?
    private(set) var reveal: [ReleaseObservation] = []
    private let defaults: UserDefaults
    private let scheduler: any ReleaseNotificationScheduling
    private var generation = UUID()
    @ObservationIgnored private var scheduling: Task<Void, Never>?
    init(defaults: UserDefaults, scheduler: (any ReleaseNotificationScheduling)? = nil) {
        self.defaults = defaults; self.scheduler = scheduler ?? ReleaseNotificationScheduler()
        state = defaults.data(forKey: "release.agenda.v1").flatMap { try? JSONDecoder().decode(ReleaseAgendaState.self, from: $0) } ?? ReleaseAgendaState()
    }
    func observe(_ observations: [ReleaseObservation], follows: [LibraryFollow], enabled: Set<String>, market: String, now: Date = Date()) {
        state.reconcile(enabled: enabled, market: market)
        let updated = observations.map { value -> ReleaseObservation in
            var value = value
            if value.date == nil, state.entries.contains(where: { $0.key == value.key && $0.date != nil }) { value.precision = .removed }
            return value
        }
        state.observe(updated, follows: follows, today: ReleaseDay.today(now))
        persist(); updateReveal(now: now); reconcileScheduling(now: now)
    }
    func reconcileScope(enabled: Set<String>, market: String, now: Date = Date()) {
        state.reconcile(enabled: enabled, market: market); persist(); updateReveal(now: now); reconcileScheduling(now: now)
    }
    func setReminder(key: String, enabled: Bool, now: Date = Date()) async {
        guard let entry = state.entries.first(where: { $0.key == key }) else { return }
        generation = UUID(); scheduling?.cancel()
        if enabled {
            guard let day = entry.day, day >= ReleaseDay.today(now) else { error = "A known date today or later is required for a reminder."; return }
            if !state.reminders.contains(key) { state.accepted[entry.event] = nil; state.accepted[entry.workEvent] = nil }
            state.reminders.insert(key); state.eligible.insert(entry.event)
        } else { state.reminders.remove(key) }
        persist()
        do {
            if enabled {
                switch await scheduler.authorization() {
                case .notDetermined:
                    let granted = try await scheduler.requestPermission(); permissionDenied = !granted
                case .denied: permissionDenied = true
                case .allowed: permissionDenied = false
                }
            }
            await refreshSchedule(now: now)
        } catch { self.error = "Your reminder choice is saved, but notifications couldn’t be scheduled. Try again." }
    }
    func reconcileScheduling(now: Date = Date()) {
        scheduling?.cancel(); generation = UUID(); let token = generation
        scheduling = Task { [weak self] in
            guard let self else { return }
            let delivered = await scheduler.deliveredEvents()
            guard !Task.isCancelled, generation == token else { return }
            state.delivered.formUnion(delivered); persist()
            await refreshSchedule(now: now)
        }
    }
    private func refreshSchedule(now: Date) async {
        let token = generation
        let authorization = await scheduler.authorization()
        guard !Task.isCancelled, generation == token else { return }
        permissionDenied = authorization == .denied
        let requests = authorization == .allowed ? ReleaseNotificationScheduler.requests(state: state, now: now) : []
        do {
            try await scheduler.replace(requests)
            guard !Task.isCancelled, generation == token else { return }
            for request in requests { state.accepted[request.event] = request.fireDate; state.accepted[request.workEvent] = request.fireDate }
            persist()
        }
        catch is CancellationError { }
        catch { self.error = "Reminders couldn’t be scheduled. Your choices are kept. Try again." }
    }
    func acknowledgeReveal() {
        let workEvents = Set(reveal.map(\.workEvent))
        for entry in state.entries where workEvents.contains(entry.workEvent) { state.revealed.insert(entry.event); state.revealed.insert(entry.workEvent) }
        reveal = []; persist()
    }
    func hide(_ key: String) { state.hidden.insert(key); persist(); updateReveal(); reconcileScheduling() }
    func queueRoute(_ key: String) { guard key.count <= 1024 else { return }; pendingRoute = key }
    func clearRoute() { pendingRoute = nil }
    func acknowledgeDelivery(_ event: String) { state.delivered.insert(event); persist() }
    func updateReveal(now: Date = Date()) { reveal = state.pendingReveal(today: ReleaseDay.today(now)) }
    func clearError() { error = nil }
    private func persist() {
        do { defaults.set(try JSONEncoder().encode(state), forKey: "release.agenda.v1") }
        catch { self.error = "Release choices couldn’t be saved. Try again." }
    }
}
