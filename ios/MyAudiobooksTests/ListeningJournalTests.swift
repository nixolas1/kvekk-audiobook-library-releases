import XCTest
@testable import MyAudiobooks

final class ListeningJournalTests: XCTestCase {
    private func event(_ id: String, _ kind: String, _ at: Double) -> PlaybackHistoryEvent {
        .init(id: id, bookID: "book", kind: kind, occurredAt: Date(timeIntervalSinceReferenceDate: at),
              location: .init(trackIndex: 0, positionSeconds: 5), recordedOffset: 0)
    }

    func testCardsKeepJournalOrderAndLongPlaysAcrossMidnightAndClockChanges() throws {
        let play = event("play", "play", 86_390)
        let pause = event("pause", "pause", 100_000)
        let rewind = event("rewind", "resume_rewind", 101_801)
        let resume = event("resume", "play", 101_802)
        let seek = event("seek", "seek", 90_000)
        let automatic = event("hidden", "chapter_changed", 99_999)
        let groups = PlaybackHistoryPresentation.sessions([seek, resume, rewind, pause, automatic, play])
        XCTAssertEqual(groups.map { $0.events.map(\.id) }, [["seek", "resume", "rewind"], ["pause", "play"]])
        let today = ListeningDay(pause.occurredAt, in: .gmt)
        let earlier = try XCTUnwrap(groups.last?.start)
        XCTAssertEqual(PlaybackHistoryPresentation.heading(start: earlier, today: today), "Last night")
        XCTAssertEqual(PlaybackHistoryPresentation.heading(start: resume, today: today), "Early this morning")
        XCTAssertEqual(PlaybackHistoryPresentation.heading(start: event("x", "play", 3600), today: today), "Yesterday before dawn")
        let shortPause = event("immediate", "play", 101_800)
        XCTAssertEqual(PlaybackHistoryPresentation.sessions([shortPause, pause, play]).count, 1)
    }

    func testSleepAndSeekUseOnlyExplicitReturnLocationsAndPreserveClockOffset() throws {
        let before = PlaybackLocation(trackIndex: 0, positionSeconds: 32, chapterTitle: "Opening")
        let after = PlaybackLocation(trackIndex: 1, positionSeconds: 3)
        for kind in ["seek", "skip_forward", "history_return", "resume_rewind", "sleep_stop"] {
            let entry = PlaybackHistoryEvent(bookID: "a", kind: kind, location: after, before: before, recordedOffset: -18_000)
            let restored = try JSONDecoder().decode(PlaybackHistoryEvent.self, from: JSONEncoder().encode(entry))
            XCTAssertEqual(restored.recordedOffset, -18_000)
            XCTAssertEqual(PlaybackHistoryPresentation.returnTarget(restored), before)
            XCTAssertTrue(PlaybackHistoryPresentation.canReturn(to: before, durations: [60, 10], linkedTracks: [0]))
            XCTAssertFalse(PlaybackHistoryPresentation.canReturn(to: before, durations: [60, 10], linkedTracks: [1]))
            XCTAssertFalse(PlaybackHistoryPresentation.canReturn(to: before, durations: [30, 10], linkedTracks: [0]))
        }
        var legacy = event("old", "sleep_stop", 1000)
        legacy.recordedOffset = nil
        let decoded = try JSONDecoder().decode(PlaybackHistoryEvent.self, from: JSONEncoder().encode(legacy))
        XCTAssertNil(decoded.recordedOffset)
        XCTAssertEqual(PlaybackHistoryPresentation.returnTarget(decoded), legacy.location)
        XCTAssertEqual(PlaybackHistoryPresentation.title("sleep_stop"), "Sleep timer ended")
        XCTAssertEqual(PlaybackHistoryPresentation.title("sleep_snooze"), "Snoozed sleep timer")
        XCTAssertEqual(PlaybackHistoryPresentation.title("unrecognized"), "Playback action")
    }

    func testPositionAndReturnUseRealChapterBoundariesEvenWhenTitlesRepeat() {
        let chapters = [
            PlaybackChapter(title: "Chapter 4: Arrival", trackIndex: 0, startSeconds: 60, endSeconds: 180),
            PlaybackChapter(title: "Chapter 4: Arrival", trackIndex: 0, startSeconds: 180, endSeconds: 240)
        ]
        let target = PlaybackLocation(trackIndex: 0, positionSeconds: 90, chapterTitle: "Chapter 4: Arrival")
        let current = PlaybackLocation(trackIndex: 0, positionSeconds: 190, chapterTitle: "Chapter 4: Arrival")
        XCTAssertEqual(PlaybackHistoryPresentation.positionLabel(target, chapters: chapters), "Chapter 4 · 0:30")
        XCTAssertEqual(PlaybackHistoryPresentation.returnLabel(target: target, current: current, chapters: chapters), "Chapter 4 · 0:30")
        XCTAssertEqual(PlaybackHistoryPresentation.returnLabel(target: target, current: target, chapters: chapters), "Here")
        let unknown = PlaybackLocation(trackIndex: 1, positionSeconds: 14)
        XCTAssertEqual(PlaybackHistoryPresentation.positionLabel(unknown, chapters: chapters), "File 2 · file time 0:14")
        XCTAssertEqual(PlaybackHistoryPresentation.positionLabel(target, chapters: []), "Chapter 4 · file time 1:30")
        for (title, expected) in [("Ch. 7 — Arrival", "Chapter 7"), ("12.5: Interlude", "Chapter 12.5"),
                                  ("7th Heaven", "7th Heaven"), ("  Opening credits  ", "Opening credits")] {
            XCTAssertEqual(PlaybackHistoryPresentation.chapterTitle(.init(trackIndex: 0, positionSeconds: 0, chapterTitle: title)), expected)
        }
    }

    func testDeltaUsesOnlyCrossedLengthsAndRejectsUnlinkedOrInvalidPositions() {
        let a = PlaybackLocation(trackIndex: 1, positionSeconds: 8)
        let b = PlaybackLocation(trackIndex: 2, positionSeconds: 3)
        XCTAssertEqual(PlaybackHistoryPresentation.delta(from: a, to: b, durations: [0, 10, 0]), 5)
        XCTAssertEqual(PlaybackHistoryPresentation.delta(from: b, to: a, durations: [0, 10, 0]), -5)
        XCTAssertNil(PlaybackHistoryPresentation.delta(from: a, to: b, durations: [10, 0, 10]))
        XCTAssertNil(PlaybackHistoryPresentation.delta(from: b, to: b, durations: [10]))
        let malformed = PlaybackLocation(trackIndex: Int.max, positionSeconds: .infinity)
        XCTAssertFalse(PlaybackHistoryPresentation.canReturn(to: malformed, durations: [10], linkedTracks: [0]))
        XCTAssertEqual(PlaybackHistoryPresentation.positionLabel(malformed, chapters: []), "Position unavailable")
        XCTAssertEqual(PlaybackHistoryPresentation.exactDuration(3723.555), "1h 2m 3s")
        XCTAssertEqual(PlaybackHistoryPresentation.exactDuration(0.95), "<1s")
        XCTAssertEqual(PlaybackHistoryPresentation.exactDuration(0), "0 seconds")
    }

    func testMeasuredClockRejectsSlowRateSeeksAndMalformedBaselines() {
        var clock = ListeningActivityClock()
        XCTAssertNil(clock.sample(book: "book", track: 0, position: 0, uptime: 0, rate: 0.5))
        XCTAssertNil(clock.sample(book: "book", track: 0, position: 8, uptime: 10, rate: 0.5))
        XCTAssertEqual(clock.previous?.position, 8)
        XCTAssertEqual(clock.sample(book: "book", track: 0, position: 9, uptime: 15, rate: 0.5), 2)
        XCTAssertNil(clock.sample(book: "book", track: 0, position: 8, uptime: 16, rate: 0.5))
        XCTAssertNil(clock.sample(book: "book", track: 0, position: -1, uptime: 17, rate: 0.5))
        XCTAssertNil(clock.previous)
        XCTAssertNil(clock.sample(book: "book", track: 0, position: 0, uptime: 18, rate: 1))
        XCTAssertNil(clock.sample(book: "book", track: 0, position: 0, uptime: 19, rate: 1))
        XCTAssertEqual(clock.sample(book: "book", track: 0, position: 1, uptime: 20, rate: 1), 1)
        clock.reset()
        XCTAssertNil(clock.previous)
    }
}

@MainActor final class ConfirmedListeningHandoffTests: XCTestCase {
    /// Synthetic receiver reports exercise the service handoff, not a real Cast device.
    private final class Route: CastPlaybackRouting {
        var active = true
        var position = 0.0
        func play() {}
        func pause() {}
        func seek(track: Int, position: Double, autoplay: Bool) { self.position = position }
        func setRate(_ rate: Float) {}
        func setVolume(_ volume: Float) {}
        func stop() {}
        func revokeSelection() {}
    }

    func testCallbackSeesPriorConfirmedSampleAndNaturalEndCountsOnlyOnce() throws {
        let suite = "ListeningHandoff." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        let scope = UUID()
        defaults.set(scope.uuidString, forKey: "listening.activity.scope.v1")
        let directory = URL.applicationSupportDirectory.appending(path: "ListeningActivity").appending(path: scope.uuidString)
        defer {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: directory)
        }
        var uptime = 100.0
        let wall = Date(timeIntervalSince1970: 1_800_000_000)
        let player = PlaybackService(defaults: defaults, monotonicClock: { uptime },
                                     wallClock: { wall.addingTimeInterval(uptime - 100) })
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "chapters", withExtension: "m4b"))
        try player.load(bookID: "book", title: "Title", urls: [fixture])
        let route = Route()
        player.castRouting = route
        defer { player.castRouting = nil; player.stop() }
        var points: [Double] = [], starts: [Date] = []
        player.onConfirmedListening = { [weak player] _, _, _, _ in
            if let value = player?.lastConfirmedStartPosition { points.append(value) }
            if let date = player?.lastConfirmedStartedAt { starts.append(date) }
        }
        player.receiveCastState(track: 0, position: 0, playing: true, finished: false)
        XCTAssertTrue(points.isEmpty)
        uptime += 1
        player.receiveCastState(track: 0, position: 1, playing: true, finished: false)
        XCTAssertEqual(points, [0])
        XCTAssertEqual(starts, [wall])
        player.returnTo(.init(trackIndex: 0, positionSeconds: 1.5))
        uptime += 0.5
        player.receiveCastState(track: 0, position: 1.5, playing: true, finished: false)
        XCTAssertEqual(points, [0], "A seek must establish a fresh baseline")
        uptime += 1.5
        player.receiveCastState(track: 0, position: player.durationSeconds, playing: false, finished: true)
        XCTAssertEqual(points, [0, 1.5])
        XCTAssertEqual(starts, [wall, wall.addingTimeInterval(1.5)])
        XCTAssertEqual(player.listeningActivity.completions.count, 1)
        player.receiveCastState(track: 0, position: player.durationSeconds, playing: false, finished: true)
        XCTAssertEqual(player.listeningActivity.completions.count, 1)
        withExtendedLifetime(route) {}
    }
}
