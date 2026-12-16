import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class FrogAvatarTests: XCTestCase {
    private let all = Set(FrogReward.allCases)

    private func fixture() throws -> (UserDefaults, URL) {
        let name = "FrogAvatarTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        addTeardownBlock {
            defaults.removePersistentDomain(forName: name)
            try? FileManager.default.removeItem(at: folder)
        }
        return (defaults, folder)
    }

    func testIndependentLayersRoundTripAndInvalidOrLockedFieldsFailClosed() throws {
        let choices: [FrogChoice] = [.speckled, .mint, .wink, .beanie, .round, .bowtie]
        let look = choices.reduce(FrogAvatar.original) { $0.selecting($1) }
        XCTAssertEqual(look.stored, "v1|speckled|mint|wink|beanie|round|bowtie")
        XCTAssertEqual(FrogAvatar.restore(look.stored, earned: []), look)
        XCTAssertEqual(FrogAvatar.restore(nil, earned: all), .original)
        XCTAssertEqual(FrogAvatar.restore("v2|speckled|mint|wink|beanie|round|bowtie", earned: all), .original)
        XCTAssertEqual(FrogAvatar.restore("v1|pond|mint", earned: all), .original)
        let (defaults, _) = try fixture()
        defaults.set("v1|starry|mint|wrong|crown|beanie|bowtie", forKey: "frog.appearance.v1")
        let wardrobe = FrogRewards(defaults: defaults)
        XCTAssertEqual(wardrobe.avatar.stored, "v1|pond|mint|happy|nohat|noglasses|bowtie")
        XCTAssertTrue(wardrobe.save(look))
        XCTAssertFalse(wardrobe.save(look.selecting(.crown)))
        XCTAssertFalse(wardrobe.save(look.selecting(.tiger)))
        XCTAssertEqual(wardrobe.avatar, look)
        XCTAssertEqual(FrogRewards(defaults: defaults).avatar, look)
    }

    func testStarterSelectionAndRandomizeRespectAllLocks() {
        for part in FrogPart.allCases {
            XCTAssertGreaterThanOrEqual(part.choices.filter { $0.available([]) }.count, 3)
            XCTAssertTrue(FrogAvatar.original[part].available([]))
        }
        XCTAssertEqual(FrogChoice.allCases.filter { $0.available([]) }.count, 33)
        XCTAssertEqual(all.count, 18)
        for reward in all {
            let choices = FrogChoice.allCases.filter { $0.reward == reward }
            XCTAssertEqual(choices.count, 1)
            guard let choice = choices.first else { continue }
            let look = FrogAvatar.original.selecting(choice)
            XCTAssertEqual(FrogAvatar.restore(look.stored, earned: [reward]), look)
            XCTAssertEqual(FrogAvatar.restore(look.stored, earned: all.subtracting([reward])), .original)
        }
        let samples: [Set<FrogReward>] = [[], [.streak2, .firstList], all]
        for earned in samples {
            var look = FrogAvatar.original
            for _ in 0..<200 {
                let next = look.randomized(earned: earned)
                XCTAssertNotEqual(look, next)
                XCTAssertTrue(next.isAvailable(earned))
                XCTAssertEqual(FrogAvatar.restore(next.stored, earned: earned), next)
                look = next
            }
        }
    }

    func testRecordedMinuteBridgesYesterdayButNotAMissedDay() throws {
        let date = try XCTUnwrap(ISO8601DateFormatter().date(from: "2027-01-01T12:00:00Z"))
        let today = ListeningDay(date, in: .gmt)
        var tally = FrogListeningTally()
        tally.add(day: today.adding(days: -2), seconds: 60)
        tally.add(day: today.adding(days: -1), seconds: 59.5)
        XCTAssertEqual(tally.progress.streak(today: today), FrogStreak(days: 0, todayMet: false))
        tally.add(day: today.adding(days: -1), seconds: 0.5)
        XCTAssertEqual(tally.progress.streak(today: today), FrogStreak(days: 2, todayMet: false))
        for seconds in [21.0, 39, 60] { tally.add(day: today, seconds: seconds) }
        XCTAssertEqual(tally.progress.streak(today: today), FrogStreak(days: 3, todayMet: true))
        XCTAssertEqual(tally.progress.streak(today: today.adding(days: 1)), FrogStreak(days: 3, todayMet: false))
        XCTAssertEqual(tally.progress.streak(today: today.adding(days: 2)), FrogStreak(days: 0, todayMet: false))
        tally.add(day: today.adding(days: 2), seconds: 60)
        XCTAssertEqual(tally.progress.streak(today: today.adding(days: 2)), FrogStreak(days: 1, todayMet: true))
        XCTAssertEqual(tally.progress.bestRun, 3)
        tally.add(day: today.adding(days: 1), seconds: 60)
        XCTAssertEqual(tally.progress.bestRun, 5)
    }

    func testLateSliceJoinsTwoLongRunsWithoutChangingEarlierSnapshot() {
        let start = ListeningDay(Date(timeIntervalSinceReferenceDate: 0), in: .gmt)
        var tally = FrogListeningTally()
        // A permutation visits both sides of the gap in non-calendar order.
        for index in 0..<365 {
            let offset = index * 37 % 365
            if offset != 180 { tally.add(day: start.adding(days: offset), seconds: 60) }
        }
        let earlier = tally.progress
        XCTAssertEqual(earlier.bestRun, 184)
        tally.add(day: start.adding(days: 180), seconds: 60)
        XCTAssertEqual(tally.progress.bestRun, 365)
        XCTAssertEqual(earlier.streak(today: start.adding(days: 364)), FrogStreak(days: 184, todayMet: true))
        XCTAssertEqual(tally.progress.streak(today: start.adding(days: 364)), FrogStreak(days: 365, todayMet: true))
    }

    func testRecordedOffsetsAndLocalCalendarSurviveDSTAndTravel() throws {
        let oslo = try XCTUnwrap(TimeZone(identifier: "Europe/Oslo"))
        let west = try XCTUnwrap(TimeZone(identifier: "America/Los_Angeles"))
        for (month, day, hours) in [(3, 29, 23), (10, 25, 25)] {
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = oslo
            let date = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: month, day: day)))
            let end = try XCTUnwrap(calendar.date(byAdding: .day, value: 1, to: date))
            XCTAssertEqual(end.timeIntervalSince(date), Double(hours * 3600))
            let starts = [date.addingTimeInterval(-60), date, end]
            let rows = starts.map { start in
                ListeningActivitySession(id: UUID(), bookID: "fixture", title: "Fixture", startedAt: start,
                    endedAt: start.addingTimeInterval(60), seconds: 60, recordedOffset: oslo.secondsFromGMT(for: start))
            }
            let progress = FrogListeningTally(sessions: rows, timeZone: west).progress
            XCTAssertEqual(progress.streak(today: ListeningDay(end, in: oslo)), FrogStreak(days: 3, todayMet: true))
            XCTAssertEqual(progress.minutes, 3)
        }
    }

    func testDistinctPlaybackFinishesAndExactThresholds() {
        var tally = FrogListeningTally()
        for (kind, work) in [("manual", "A"), ("seek", "B"), ("playback", "C"), ("playback", "C"), ("playback", "")] {
            tally.finish(work: work, kind: kind)
        }
        XCTAssertEqual(tally.progress.books, 1)
        XCTAssertEqual(tally.progress.unlocked, [.book1])
        let first = ListeningDay(Date(timeIntervalSinceReferenceDate: 0), in: .gmt)
        for index in 1...60 {
            tally.add(day: first.adding(days: index), seconds: 60)
            for reward in all {
                switch reward.goal {
                case .minutes(let n), .streak(let n): XCTAssertEqual(tally.progress.unlocked.contains(reward), index >= n)
                default: break
                }
            }
        }
        XCTAssertNil(tally.progress.nextStreak(earned: []))
        var boundary = FrogListeningTally()
        boundary.add(day: first, seconds: 299.99)
        XCTAssertFalse(boundary.progress.unlocked.contains(.minutes5))
        boundary.add(day: first, seconds: 0.02)
        XCTAssertEqual(boundary.progress.unlocked, [.minutes5])
        for reward in all {
            switch reward.goal {
            case .minutes(let n), .books(let n):
                var progress = FrogListeningTally().progress
                progress.minutes = n - 1
                progress.books = n - 1
                XCTAssertFalse(progress.unlocked.contains(reward))
                progress.minutes = n
                progress.books = n
                XCTAssertTrue(progress.unlocked.contains(reward))
            default: break
            }
        }
    }

    func testRelaunchClearAndResetPreserveOnlyEarnedItemsInTheSameSuite() throws {
        let (defaults, folder) = try fixture()
        let (other, _) = try fixture()
        let now = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-12T12:00:00Z"))
        let store = ListeningActivityStore(defaults: defaults, root: folder, now: now, timeZone: .gmt)
        for delta in [-1, 0] {
            let day = try XCTUnwrap(ListeningDay.calendar.date(byAdding: .day, value: delta, to: now))
            for index in 1...4 {
                store.record(bookID: "book", title: "Fixture", seconds: 15,
                             endingAt: day.addingTimeInterval(Double(index * 15)), timeZone: .gmt)
            }
        }
        store.recordCompletion(bookID: "book", at: now.addingTimeInterval(60), timeZone: .gmt)
        let wardrobe = store.frogRewards
        wardrobe.earn(.firstList)
        XCTAssertEqual(wardrobe.earned, [.firstList, .book1, .streak2])
        let earnedLook = FrogAvatar.original.selecting(.rose).selecting(.love)
        XCTAssertTrue(wardrobe.save(earnedLook))
        store.clear(now: now)
        store.setEnabled(false, now: now)
        store.record(bookID: "book", title: "Fixture", seconds: 15, endingAt: now.addingTimeInterval(30))
        store.recordCompletion(bookID: "book", at: now.addingTimeInterval(30))
        XCTAssertTrue(store.sessions.isEmpty)
        XCTAssertTrue(store.completions.isEmpty)
        XCTAssertEqual(wardrobe.progress.minutes, 0)
        let reopened = ListeningActivityStore(defaults: defaults, root: folder, now: now, timeZone: .gmt)
        XCTAssertEqual(reopened.frogRewards.avatar, earnedLook)
        XCTAssertEqual(reopened.frogRewards.earned, wardrobe.earned)
        XCTAssertTrue(reopened.frogRewards.save(.original))
        XCTAssertEqual(FrogRewards(defaults: defaults).earned, wardrobe.earned)
        XCTAssertEqual(FrogRewards(defaults: defaults).avatar, .original)
        XCTAssertTrue(FrogRewards(defaults: other).earned.isEmpty)
        XCTAssertEqual(FrogRewards(defaults: other).avatar, .original)
    }

    func testOnlyPersistedLibraryActionsEarnItemsAndDeletionKeepsThem() throws {
        let (defaults, folder) = try fixture()
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let memory = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [memory])
        let rewards = FrogRewards(defaults: defaults)
        let library = try LibraryStore(container: database, audioRoot: folder, frogRewards: rewards)
        let book = LibraryBook(title: "The Pond Reader", author: "QA Fixture", tracks: [
            AudioTrack(filename: "fixture.wav", title: "A short chapter", duration: 90)
        ])
        library.context.insert(book)
        try library.context.save()
        try library.reload()
        try library.setLibraryFinished(book, true)
        XCTAssertThrowsError(try library.createLibraryList(name: " "))
        XCTAssertThrowsError(try library.addBookmark(bookID: "missing", trackIndex: 0, positionSeconds: 12))
        XCTAssertTrue(rewards.earned.isEmpty)

        let list = try library.createLibraryList(name: "Pond picks")
        XCTAssertEqual(rewards.earned, [.firstList])
        let mark = try library.addBookmark(bookID: book.id, trackIndex: 0, positionSeconds: 12)
        XCTAssertEqual(rewards.earned, [.firstList, .firstBookmark])
        let (other, _) = try fixture()
        let existing = FrogRewards(defaults: other)
        _ = try LibraryStore(container: database, audioRoot: folder, frogRewards: existing)
        XCTAssertEqual(existing.earned, rewards.earned)
        try library.deleteLibraryList(id: list.id)
        try library.removeBookmark(id: mark.id)
        XCTAssertEqual(FrogRewards(defaults: defaults).earned, [.firstList, .firstBookmark])
    }

    func testOnlyExplicitSafeSwitchesEarnTheSourceReward() {
        XCTAssertFalse(FrogReward.earnsSource(id: "audible", wasEnabled: true, isEnabled: true))
        XCTAssertFalse(FrogReward.earnsSource(id: "audible", wasEnabled: true, isEnabled: false))
        for id in ["audiobookbay", "soulseek", "hoopla", "unknown", "third.party"] {
            XCTAssertFalse(FrogReward.earnsSource(id: id, wasEnabled: false, isEnabled: true))
        }
        for id in ["org.archive.librivox", "org.librivox.official", "audiobookdb", "audible", "kobo", "no.deichman.libby"] {
            XCTAssertTrue(FrogReward.earnsSource(id: id, wasEnabled: false, isEnabled: true))
        }
    }
}
