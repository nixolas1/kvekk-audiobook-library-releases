import XCTest
@testable import MyAudiobooks

final class ChapterHistoryLogicTests: XCTestCase {
    func testChapterLoaderFallsBackToActualAvailableLocale() async throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "chapters", withExtension: "m4b"))
        let chapters = await ChapterLoader.load(url: url, track: 0, duration: 3,
            preferredLanguages: ["zz-ZZ"])
        XCTAssertEqual(chapters.map(\.title), ["Opening", "Finale"])
        XCTAssertEqual(chapters.map(\.startSeconds), [0, 1.5])
    }

    func testChapterNormalizationCoversFileSortsDeduplicatesAndCleansTitles() {
        let chapters = PlaybackTimeline.chapters(track: 2, filename: "fallback", duration: 12,
            raw: [("Later\n chapter", 7), ("", 3), ("Opening", -4), ("Named duplicate", 3), ("Out of range", 15), ("Invalid", .nan)])
        XCTAssertEqual(chapters.map(\.title), ["Opening", "Named duplicate", "Later chapter"])
        XCTAssertEqual(chapters.map(\.startSeconds), [0, 3, 7])
        XCTAssertEqual(chapters.map(\.endSeconds), [3, 7, 12])
        XCTAssertEqual(chapters.map(\.trackIndex), [2, 2, 2])
    }

    func testFallbackAndLeadingMetadataCoverWholeFile() {
        XCTAssertEqual(PlaybackTimeline.chapters(track: 0, filename: "File one", duration: 10, raw: []).first?.title, "File one")
        let chapter = PlaybackTimeline.chapters(track: 0, filename: "File one", duration: 10, raw: [("Late marker", 5)]).first
        XCTAssertEqual(chapter?.startSeconds, 0)
        XCTAssertEqual(chapter?.endSeconds, 10)
    }

    func testWholeBookBoundaryAndUnknownDurations() {
        let durations: [Double] = [10, 20, 30]
        XCTAssertEqual(PlaybackTimeline.absolute(track: 2, seconds: 4, durations: durations), 34)
        let boundary = PlaybackTimeline.location(absolute: 10, durations: durations)
        XCTAssertEqual(boundary?.track, 1)
        XCTAssertEqual(boundary?.seconds, 0)
        XCTAssertEqual(PlaybackTimeline.location(absolute: -10, durations: durations)?.seconds, 0)
        XCTAssertEqual(PlaybackTimeline.location(absolute: 100, durations: durations)?.seconds, 30)
        XCTAssertNil(PlaybackTimeline.absolute(track: 1, seconds: 3, durations: [0, 10]))
        XCTAssertNil(PlaybackTimeline.location(absolute: 10, durations: [10, .nan]))
    }

    func testHistoryReturnPrefersBeforeAndDeltaRequiresKnownCrossedLengths() {
        let before = PlaybackLocation(trackIndex: 0, positionSeconds: 8)
        let after = PlaybackLocation(trackIndex: 1, positionSeconds: 3)
        let event = PlaybackHistoryEvent(bookID: "book", kind: "skip_forward", location: after, before: before)
        XCTAssertEqual(PlaybackHistoryPresentation.returnTarget(event), before)
        XCTAssertEqual(PlaybackHistoryPresentation.delta(from: before, to: after, durations: [10, 20]), 5)
        XCTAssertNil(PlaybackHistoryPresentation.delta(from: before, to: after, durations: [0, 20]))
        let legacy = PlaybackHistoryEvent(bookID: "book", kind: "pause", location: after)
        XCTAssertEqual(PlaybackHistoryPresentation.returnTarget(legacy), after)
    }

    func testRewindAndFadeMatchPauseDurationAndBounds() {
        XCTAssertEqual(PlaybackTimeline.rewindSeconds(pauseSeconds: 9, enabled: true, maximum: 30), 0)
        XCTAssertEqual(PlaybackTimeline.rewindSeconds(pauseSeconds: 86400, enabled: true, maximum: 30), 30)
        XCTAssertEqual(PlaybackTimeline.rewindSeconds(pauseSeconds: 200000, enabled: true, maximum: 30), 30)
        XCTAssertEqual(PlaybackTimeline.rewindSeconds(pauseSeconds: 86400, enabled: false, maximum: 30), 0)
        XCTAssertEqual(PlaybackTimeline.fadeGain(remaining: 15, fadeSeconds: 30), 0.5)
        XCTAssertEqual(PlaybackTimeline.fadeGain(remaining: 50, fadeSeconds: 30), 1)
        XCTAssertEqual(PlaybackTimeline.fadeGain(remaining: -1, fadeSeconds: 30), 0)
        XCTAssertEqual(PlaybackTimeline.fadeGain(remaining: 0, fadeSeconds: 0), 1)
    }

    func testDynamicRewindAndroidGoldenThresholdsAndDefaultProfile() {
        let profile = PlaybackPreferences()
        XCTAssertTrue(profile.resumeRewindEnabled)
        XCTAssertEqual(profile.resumeRewindMaxSeconds, 30)
        XCTAssertEqual(profile.resumeRewindMaxPauseMinutes, 60)
        let goldens: [(Double, Double)] = [(0, 0), (9.999, 0), (10, 1), (198, 8), (199, 8),
                                          (300, 10), (900, 18), (1800, 24), (3600, 30), (86400, 30)]
        for (pause, expected) in goldens {
            XCTAssertEqual(PlaybackTimeline.rewindSeconds(pauseSeconds: pause, enabled: true, maximum: 30), expected)
        }
        let saved = SavedPlaybackPause(bookID: "book", track: 1, positionSeconds: 100, at: Date(timeIntervalSince1970: 100000))
        XCTAssertEqual(saved.rewindAmount(bookID: "book", track: 1, position: 100.2,
                                          now: Date(timeIntervalSince1970: 103600), preferences: profile), 30)
        XCTAssertEqual(saved.rewindAmount(bookID: "book", track: 1, position: 101,
                                          now: Date(timeIntervalSince1970: 103600), preferences: profile), 0)
        XCTAssertEqual(saved.rewindAmount(bookID: "book", track: 1, position: 100,
                                          now: Date(timeIntervalSince1970: 99000), preferences: profile), 0)
    }

    func testPreferencesPersistInIsolatedSuiteAndRejectInvalidValues() throws {
        let name = "PlaybackPreferenceTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let store = PlaybackPreferenceStore(defaults: defaults)
        var preferences = PlaybackPreferences()
        preferences.rate = 1.6
        preferences.pitchSemitones = -2
        preferences.eqGains = [1, 2, 3, 4, 5]
        preferences.backwardSeconds = 15
        store.save(preferences)
        XCTAssertEqual(store.load(), preferences)
        preferences.rate = .infinity
        preferences.eqGains = [.nan, -99]
        preferences.timeMode = "tampered"
        let sanitized = preferences.sanitized()
        XCTAssertEqual(sanitized.rate, 1)
        XCTAssertEqual(sanitized.eqGains, [0, -12, 0, 0, 0])
        XCTAssertEqual(sanitized.timeMode, "chapter")
    }

    func testActualM4BEmbeddedChaptersAreExtracted() async throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "chapters", withExtension: "m4b"))
        let chapters = await ChapterLoader.load(url: url, track: 0, duration: 3)
        XCTAssertEqual(chapters.map(\.title), ["Opening", "Finale"])
        XCTAssertEqual(chapters.map(\.startSeconds), [0, 1.5])
        XCTAssertEqual(chapters.map(\.endSeconds), [1.5, 3])
    }
}
