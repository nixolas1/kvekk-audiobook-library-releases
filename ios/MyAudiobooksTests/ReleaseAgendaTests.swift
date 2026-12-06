import XCTest
@testable import MyAudiobooks

private actor ReleaseSchedulerFixture: ReleaseNotificationScheduling {
    var status: ReleaseNotificationAuthorization = .denied
    var permissionCalls = 0
    var scheduled: [ReleaseNotificationRequest] = []
    func authorization() async -> ReleaseNotificationAuthorization { status }
    func requestPermission() async throws -> Bool { permissionCalls += 1; return status == .allowed }
    func replace(_ requests: [ReleaseNotificationRequest]) async throws { scheduled = requests }
    func deliveredEvents() async -> Set<String> { [] }
    func allow() { status = .allowed }
}
@MainActor final class ReleaseAgendaTests: XCTestCase {
    private let market = AudibleMarket.all[0]
    private func book(_ id: String = "B012345678", date: String? = "2026-11-11", author: String = "Writer", series: String? = nil) -> SourceBook {
        SourceBook(sourceID: "audible", bookID: id, title: id, author: author, summary: "", coverURL: nil, series: series, narrator: nil, releaseDate: date, durationSeconds: 100, sizeBytes: 1000, price: nil, availability: nil, tags: [], sourceURL: "https://www.audible.com/pd/Title/" + id)
    }
    private func day(_ raw: String) -> ReleaseDay { ReleaseDay.parse(raw)! }
    private func observations(_ books: [SourceBook]) -> [ReleaseObservation] { ReleaseEvidence.observations(candidates: books, saved: [], follows: [LibraryFollow(kind: "author", name: "Writer")], market: market) }
    func testPrecisionRejectsInvalidDatesAndPreservesMonthUnknown() {
        XCTAssertEqual(ReleaseDay.precision("2026-11-11"), .day)
        XCTAssertEqual(ReleaseDay.precision("2026-11"), .month)
        XCTAssertEqual(ReleaseDay.precision("2026"), .unknown)
        XCTAssertEqual(ReleaseDay.precision("2026-02-30"), .unknown)
        XCTAssertEqual(ReleaseDay.precision("2026-13"), .unknown)
    }
    func testRecordingEvidenceRejectsForeignMarketWrongProductAndAmbiguousSeries() {
        var foreign = book(); foreign.sourceMarketplace = "uk"
        XCTAssertFalse(ReleaseEvidence.hasRecordingEvidence(foreign, market: market))
        var wrongURL = book(); wrongURL.sourceURL = "https://www.audible.com/pd/Other/B099999999"
        XCTAssertFalse(ReleaseEvidence.hasRecordingEvidence(wrongURL, market: market))
        var wrongHost = book(); wrongHost.sourceURL = "https://www.audible.co.uk/pd/Title/B012345678"
        XCTAssertFalse(ReleaseEvidence.hasRecordingEvidence(wrongHost, market: market))
        let a = book(series: "Shared #1"), b = book("B012345679", author: "Other Writer", series: "Shared #1")
        let follow = [LibraryFollow(kind: "series", name: "Shared")]
        XCTAssertTrue(ReleaseEvidence.observations(candidates: [a, b], saved: [], follows: follow, market: market).isEmpty)
        let scoped = ReleaseEvidence.observations(candidates: [a, b], saved: [ReleaseEvidence.Saved(book: a, listened: false)], follows: follow, market: market)
        XCTAssertEqual(scoped.map { $0.book.author }, ["Writer"])
    }
    func testInitialAndNewFollowPastReleasesAreSilentButFutureBecomesEligible() {
        var state = ReleaseAgendaState()
        let follow = [LibraryFollow(kind: "author", name: "Writer")]
        state.observe(observations([book(date: "2026-11-09"), book("B012345679", date: "2026-11-11")]), follows: follow, today: day("2026-11-10"))
        XCTAssertTrue(state.pendingReveal(today: day("2026-11-10")).isEmpty)
        XCTAssertEqual(state.pendingReveal(today: day("2026-11-11")).map(\.book.bookID), ["B012345679"])
        state.followBaseline = []; state.observe(observations([book(date: "2026-11-09")]), follows: follow, today: day("2026-11-10"))
        XCTAssertTrue(state.pendingReveal(today: day("2026-11-10")).isEmpty)
    }
    func testNotificationDedupRescheduleAndNoEarlierDayReplay() throws {
        var state = ReleaseAgendaState()
        var first = try XCTUnwrap(observations([book(date: "2026-11-11")]).first)
        var edition = first; edition = ReleaseObservation(key: "edition", workKey: first.workKey, book: first.book, market: first.market, date: first.date, precision: .day, explicitFollow: true, checkedAt: Date(), reason: "Following")
        state.entries = [first, edition]; state.reminders = [first.key, edition.key]
        let calendar = ReleaseDay.localCalendar, now = day("2026-11-10").date(calendar: calendar)!
        let requests = ReleaseNotificationScheduler.requests(state: state, now: now, calendar: calendar)
        XCTAssertEqual(requests.count, 1)
        XCTAssertEqual(calendar.component(.hour, from: requests[0].fireDate), 10)
        first.date = "2026-11-12"; state.entries = [first]
        XCTAssertNotEqual(ReleaseNotificationScheduler.requests(state: state, now: now)[0].id, requests[0].id)
        XCTAssertTrue(ReleaseNotificationScheduler.requests(state: state, now: day("2026-11-13").date()!).isEmpty)
    }
    func testSourceMarketSuspendsChoiceAndTimezoneRebuildKeepsTenLocal() throws {
        var state = ReleaseAgendaState(); state.entries = observations([book()]); state.reminders = Set(state.entries.map(\.key))
        state.reconcile(enabled: [], market: "us")
        XCTAssertTrue(state.entries.isEmpty); XCTAssertEqual(state.reminders.count, 1)
        state.reconcile(enabled: ["audible"], market: "us")
        XCTAssertEqual(state.entries.count, 1)
        var oslo = Calendar(identifier: .gregorian); oslo.timeZone = TimeZone(identifier: "Europe/Oslo")!
        var tokyo = oslo; tokyo.timeZone = TimeZone(identifier: "Asia/Tokyo")!
        let now = day("2026-11-10").date(calendar: oslo)!
        let a = try XCTUnwrap(ReleaseNotificationScheduler.requests(state: state, now: now, calendar: oslo).first)
        let b = try XCTUnwrap(ReleaseNotificationScheduler.requests(state: state, now: now, calendar: tokyo).first)
        XCTAssertNotEqual(a.fireDate, b.fireDate)
        XCTAssertEqual(oslo.component(.hour, from: a.fireDate), 10); XCTAssertEqual(tokyo.component(.hour, from: b.fireDate), 10)
    }
    func testScopeChangeImmediatelySuspendsOffRootAgendaAndCancelsPendingRequests() async throws {
        let name = UUID().uuidString, defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let scheduler = ReleaseSchedulerFixture(); await scheduler.allow()
        let store = ReleaseAgendaStore(defaults: defaults, scheduler: scheduler)
        let now = day("2026-11-10").date()!
        store.observe(observations([book()]), follows: [LibraryFollow(kind: "author", name: "Writer")], enabled: ["audible"], market: "us", now: now)
        let key = try XCTUnwrap(store.state.entries.first?.key)
        await store.setReminder(key: key, enabled: true, now: now)
        store.reconcileScope(enabled: [], market: "us", now: now)
        XCTAssertTrue(store.state.entries.isEmpty); XCTAssertEqual(store.state.suspended.count, 1)
        XCTAssertTrue(store.state.reminders.contains(key))
        for _ in 0..<100 { if (await scheduler.scheduled).isEmpty { break }; await Task.yield() }
        let disabled = await scheduler.scheduled; XCTAssertTrue(disabled.isEmpty)
        store.reconcileScope(enabled: ["audible"], market: "uk", now: now)
        XCTAssertTrue(store.state.entries.isEmpty); XCTAssertTrue(store.state.reminders.contains(key))
        store.reconcileScope(enabled: ["audible"], market: "us", now: now)
        XCTAssertEqual(store.state.entries.map(\.key), [key])
        for _ in 0..<100 { if !(await scheduler.scheduled).isEmpty { break }; await Task.yield() }
        let restored = await scheduler.scheduled; XCTAssertEqual(restored.map(\.entryKey), [key])
    }
    func testPermissionDeniedKeepsExplicitChoiceAndDoesNotRequestOnObserve() async throws {
        let name = UUID().uuidString, defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let scheduler = ReleaseSchedulerFixture(), store = ReleaseAgendaStore(defaults: defaults, scheduler: scheduler)
        let now = day("2026-11-10").date()!
        store.observe(observations([book()]), follows: [LibraryFollow(kind: "author", name: "Writer")], enabled: ["audible"], market: "us", now: now)
        await Task.yield()
        let permissionCalls = await scheduler.permissionCalls; XCTAssertEqual(permissionCalls, 0)
        let key = try XCTUnwrap(store.state.entries.first?.key)
        await store.setReminder(key: key, enabled: true, now: now)
        XCTAssertTrue(store.state.reminders.contains(key)); XCTAssertTrue(store.permissionDenied)
        let deniedRequests = await scheduler.scheduled; XCTAssertTrue(deniedRequests.isEmpty)
        await scheduler.allow(); store.reconcileScheduling(now: now)
        for _ in 0..<50 { if !(await scheduler.scheduled).isEmpty { break }; await Task.yield() }
        let allowedRequests = await scheduler.scheduled; XCTAssertEqual(allowedRequests.count, 1)
    }
}

private actor DelayedReleaseCenter: ReleaseNotificationCenterServing {
    private var requests: [String: ReleaseNotificationRequest] = [:]
    private var continuation: CheckedContinuation<Void, Never>?
    var held = false
    var delayNext = true
    func authorization() async -> ReleaseNotificationAuthorization { .allowed }
    func requestPermission() async throws -> Bool { true }
    func pendingIDs() async -> [String] { Array(requests.keys) }
    func remove(_ identifiers: [String]) async { for id in identifiers { requests[id] = nil } }
    func add(_ request: ReleaseNotificationRequest) async throws {
        if delayNext { delayNext = false; held = true; await withCheckedContinuation { continuation = $0 } }
        requests[request.id] = request
    }
    func release() { continuation?.resume(); continuation = nil; held = false }
    func deliveredEvents() async -> Set<String> { [] }
}
@MainActor final class ReleaseSchedulerRaceTests: XCTestCase {
    func testOldDelayedAddCannotSurviveNewDisableSnapshot() async throws {
        let center = DelayedReleaseCenter(), scheduler = ReleaseNotificationScheduler(center: center)
        let request = ReleaseNotificationRequest(id: "kvekk.release.old", entryKey: "old", event: "old:day", workEvent: "work:day", title: "Book", fireDate: Date().addingTimeInterval(60))
        let first = Task { try await scheduler.replace([request]) }
        for _ in 0..<100 { if await center.held { break }; await Task.yield() }
        let disabled = Task { try await scheduler.replace([]) }
        await Task.yield(); await center.release()
        try await first.value; try await disabled.value
        let pending = await center.pendingIDs(); XCTAssertTrue(pending.isEmpty)
    }
    func testOldDelayedAddCannotSurviveChangedReleaseDate() async throws {
        let center = DelayedReleaseCenter(), scheduler = ReleaseNotificationScheduler(center: center)
        let old = ReleaseNotificationRequest(id: "kvekk.release.old", entryKey: "recording", event: "old-day", workEvent: "work-old-day", title: "Book", fireDate: Date().addingTimeInterval(60))
        let updated = ReleaseNotificationRequest(id: "kvekk.release.new", entryKey: "recording", event: "new-day", workEvent: "work-new-day", title: "Book", fireDate: Date().addingTimeInterval(120))
        let first = Task { try await scheduler.replace([old]) }
        for _ in 0..<100 { if await center.held { break }; await Task.yield() }
        let changed = Task { try await scheduler.replace([updated]) }
        await Task.yield(); await center.release()
        try await first.value; try await changed.value
        let pending = await center.pendingIDs(); XCTAssertEqual(pending, [updated.id])
    }
    func testAcceptedPastFireTimeNeverReschedulesImmediateNotificationAfterDismissal() throws {
        let decoded = try JSONDecoder().decode(ReleaseAgendaState.self, from: Data("{}".utf8))
        XCTAssertTrue(decoded.reminders.isEmpty)
        let now = Date(), today = ReleaseDay.today(now)
        let source = SourceBook(sourceID: "audible", bookID: "B012345678", title: "Book", author: "Writer", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: today.text, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        let entry = ReleaseObservation(key: "recording", workKey: source.workKey, book: source, market: "us", date: today.text, precision: .day, explicitFollow: true, checkedAt: now, reason: "Following")
        var state = ReleaseAgendaState(); state.entries = [entry]; state.reminders = [entry.key]
        state.accepted[entry.workEvent] = now.addingTimeInterval(-1)
        XCTAssertTrue(ReleaseNotificationScheduler.requests(state: state, now: now).isEmpty)
    }
}
