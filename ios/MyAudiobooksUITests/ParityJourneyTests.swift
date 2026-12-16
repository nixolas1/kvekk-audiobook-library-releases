import UIKit
import XCTest

@MainActor func waitForSettledBars(_ app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
    // Picker values and menu actions can update before the navigation and tab bars
    // finish transitioning. Compare just those regions, excluding clocks and artwork.
    let navigation = app.navigationBars.firstMatch
    let tabs = app.tabBars.firstMatch
    var previous: [Data]?
    let stable = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
        guard navigation.exists, tabs.exists else { return false }
        let bars = [navigation.screenshot().pngRepresentation, tabs.screenshot().pngRepresentation]
        defer { previous = bars }
        return bars == previous
    }, object: app)
    XCTAssertEqual(XCTWaiter.wait(for: [stable], timeout: 8), .completed, file: file, line: line)
}

@MainActor func assertHooplaHidden(_ app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
    let references = NSPredicate(format: "identifier CONTAINS[c] %@ OR label CONTAINS[c] %@", "hoopla", "Hoopla")
    XCTAssertFalse(app.descendants(matching: .any).matching(references).firstMatch.exists,
                   "iPhone setup and source management must not offer Hoopla.", file: file, line: line)
}

/// Optional QA mirror. XCTest attachments remain the source of record.
@MainActor func saveLiveCapture(_ screenshot: XCUIScreenshot, name: String) {
    guard let path = ProcessInfo.processInfo.environment["KVEKK_UI_CAPTURES"], path.hasPrefix("/"),
          !name.isEmpty, name.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" }) else { return }
    let destination = URL(fileURLWithPath: path, isDirectory: true).appendingPathComponent(name + ".png")
    do { try screenshot.pngRepresentation.write(to: destination, options: .atomic) }
    catch { print("Optional screenshot mirror unavailable for \(name).") }
}

/// Each journey owns a new DEBUG library. Relaunches keep its UUID but remove
/// the import argument so a lost book cannot be silently replaced by the seed.
final class ParityJourneyTests: XCTestCase {
    private enum Fixture {
        case wave, coverBands, chapters, series

        var arguments: [String] {
            switch self {
            case .wave: ["-seed-fixture", "-seed-fixture-cover"]
            case .coverBands: ["-seed-fixture", "-seed-fixture-cover", "-seed-cover-bands"]
            case .chapters: ["-seed-chapter-fixture"]
            case .series: ["-seed-series-read-fixture"]
            }
        }
    }

    @MainActor func testSetupEmptyLibraryThenImportedRecordingAndSourceDisclosure() {
        let app = launch(showSetup: true)
        defer { app.terminate() }
        ready(app.staticTexts["Welcome to Kvekk"])
        tap(app.buttons["Continue"])
        ready(app.staticTexts["Choose your sources"])
        let audible = app.switches["source-enabled-audible"].firstMatch
        assertValue("1", of: audible)
        assertHooplaHidden(app)
        tap(app.buttons["Start with free sources"])
        assertValue("0", of: audible)
        capture("setup-free-sources-light", app)
        tap(app.buttons["Continue"])
        ready(app.buttons["Choose audiobook folder"])
        tap(app.buttons["Continue"])
        ready(app.staticTexts["All set."])
        tap(app.buttons["Browse books"])
        ready(app.navigationBars["Discover"])
        tap(app.tabBars.buttons["Library"])
        let empty = app.staticTexts["Find your first listen"]
        ready(empty)
        ready(app.buttons["Browse Books"])
        ready(app.buttons["Import Audio Files"])
        XCTAssertFalse(app.staticTexts["0 books"].exists)
        capture("library-empty-light", app)

        relaunch(app, importing: .wave)
        let book = app.buttons["Open Listening fixture"]
        ready(book, timeout: 20)
        XCTAssertEqual(book.value as? String, "On device")
        XCTAssertFalse(empty.exists)
        XCTAssertFalse(app.buttons["Skip setup"].exists)
        ready(app.buttons["Play Listening fixture"])
        capture("library-imported-light", app)
        tap(book)
        ready(app.staticTexts["Length"])
        ready(app.buttons["Play"])
        ready(app.staticTexts["Added to library"])
        XCTAssertFalse(app.buttons["Add to library"].exists)
        XCTAssertEqual(app.buttons.matching(identifier: "Book options").count, 1)
        // No bundled catalog contains this local tone. An unrelated recording
        // must not become an alternative simply because a source returned hits.
        let noMatch = app.staticTexts["No matching recordings from your enabled sources."]
        XCTAssertTrue(noMatch.waitForExistence(timeout: 15))
        capture("saved-recording-light", app)
        reveal(noMatch, in: app)
        let sources = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Sources")).firstMatch
        ready(app.buttons["Refresh Sources"])
        assertValue("Expanded", of: sources)
        capture("saved-recording-sources-light", app)
        tap(sources)
        assertValue("Collapsed", of: sources)
        XCTAssertTrue(noMatch.waitForNonExistence(timeout: 5))
        tap(sources)
        assertValue("Expanded", of: sources)
        XCTAssertTrue(noMatch.waitForExistence(timeout: 5))
        tap(app.navigationBars.buttons.firstMatch)
        ready(book)
    }

    @MainActor func testDiscoverAndSuggestionsRespectSeriesOrder() {
        let app = launch(.series)
        defer { app.terminate() }
        ready(app.staticTexts["4 books"], timeout: 15)
        tap(app.tabBars.buttons["Discover"])
        ready(app.navigationBars["Discover"])
        ready(app.buttons["See Releases"])
        let next = app.buttons["series-options-lantern-1"]
        ready(next, timeout: 15)
        ready(app.staticTexts["Next in your series"].firstMatch)
        XCTAssertTrue(next.label.contains("The Lantern Road 1"))
        XCTAssertFalse(app.buttons["series-options-lantern-2"].exists)
        capture("discover-for-you-series-light", app)

        tap(app.tabBars.buttons["Library"])
        let open = app.buttons["librarySuggestions.open"]
        XCTAssertFalse(open.exists)
        tap(app.buttons["Display"])
        tap(app.buttons["Library suggestions"])
        let enabled = app.switches["librarySuggestions.enabled"].firstMatch
        assertValue("0", of: enabled)
        tap(enabled)
        assertValue("1", of: enabled)
        capture("library-suggestions-settings-light", app)
        tap(app.navigationBars["Library suggestions"].buttons.firstMatch)
        tap(open)
        ready(app.navigationBars["Suggestions"])
        let heading = app.staticTexts["librarySuggestions.resultHeading"].firstMatch
        ready(heading)
        XCTAssertEqual(heading.label, "Recommended next")
        let rows = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "The Lantern Road"))
        ready(rows.firstMatch)
        XCTAssertEqual(rows.count, 1)
        XCTAssertTrue(rows.firstMatch.label.contains("The Lantern Road 1"))
        capture("library-suggestions-next-up-light", app)
        tap(app.navigationBars["Suggestions"].buttons.firstMatch)
        ready(open)
        XCTAssertTrue(app.staticTexts["4 books"].exists)
    }

    @MainActor func testDownloadsEmptyThenLocalFileDisclosureAndPlayback() throws {
        let app = launch()
        defer { app.terminate() }
        let collection = app.buttons["Library collection"]
        tap(collection)
        tap(app.buttons["Downloads"])
        assertValue("Downloads", of: collection)
        ready(app.staticTexts["No Downloads"])
        ready(app.buttons["Add Audio URL"])
        capture("downloads-empty-light", app)

        // The Downloads screen includes saved local recordings. Import a WAV
        // through the app instead of creating a network transfer for a capture.
        relaunch(app, importing: .wave)
        ready(app.buttons["Play Listening fixture"], timeout: 20)
        tap(collection)
        tap(app.buttons["Downloads"])
        assertValue("Downloads", of: collection)
        ready(app.staticTexts["Ready to play"])
        XCTAssertFalse(app.staticTexts["No Downloads"].exists)
        let files = app.buttons["Show Files (1)"]
        reveal(files, in: app)
        let names = app.staticTexts.matching(identifier: "Listening fixture")
        let titles = names.count
        tap(files)
        ready(app.buttons["Hide Files"])
        XCTAssertEqual(names.count, titles + 1)
        ready(names.element(boundBy: titles))
        capture("downloads-ready-files-light", app)
        tap(app.buttons["Hide Files"])
        ready(files)
        XCTAssertEqual(names.count, titles)
        try playAndPause(app)
        minimize(app)
        assertValue("Downloads", of: collection)
        ready(app.staticTexts["Ready to play"])
        tap(app.tabBars.buttons["Profile"])
        let preferences = app.buttons["Downloads"]
        reveal(preferences, in: app)
        tap(preferences)
        ready(app.navigationBars["Downloads"])
        let concurrency = app.steppers["downloads-concurrency"]
        reveal(concurrency, in: app)
        assertValue("2", of: concurrency)
        capture("downloads-concurrency-intermediate", app)
        let decrease = concurrency.buttons["downloads-concurrency-Decrement"]
        let increase = concurrency.buttons["downloads-concurrency-Increment"]
        tap(decrease)
        assertValue("1", of: concurrency)
        tap(increase)
        tap(increase)
        assertValue("3", of: concurrency)
        tap(decrease)
        assertValue("2", of: concurrency)
    }

    @MainActor func testFreshNativeSourcesShowOptInAndAccountAdapters() {
        // Only this journey loads the real provider registry. Inspect the
        // switches in a new account namespace without signing in or searching.
        let app = launch(showSetup: true, nativeSources: true)
        defer { app.terminate() }
        tap(app.buttons["Continue"], timeout: 15)
        ready(app.staticTexts["Choose your sources"])
        assertHooplaHidden(app)
        let downpour = app.switches["source-enabled-downpour"].firstMatch
        reveal(downpour, in: app)
        assertValue("1", of: downpour)
        assertHooplaHidden(app)
        capture("setup-native-accounts-light", app)
        tap(app.buttons["Skip setup"])
        ready(app.tabBars.buttons["Library"])
        openSources(app)
        assertHooplaHidden(app)
        for id in ["audiobookbay", "soulseek"] {
            assertValue("0", of: app.switches["source-enabled-" + id].firstMatch)
        }
        capture("sources-native-opt-in-light", app)
        for id in ["downpour", "kobo", "librofm"] {
            let control = app.switches["source-enabled-" + id].firstMatch
            reveal(control, in: app)
            assertValue("1", of: control)
            assertHooplaHidden(app)
        }
        capture("sources-native-accounts-light", app)
        tap(app.navigationBars["Sources"].buttons.firstMatch)
        ready(app.navigationBars["Profile"])
    }

    @MainActor func testWeeklyBackupFileChoiceCanBeCancelledWithoutEnablingIt() {
        let app = launch(.wave)
        defer { app.terminate() }
        ready(app.buttons["Play Listening fixture"], timeout: 20)
        tap(app.tabBars.buttons["Profile"])
        let backup = app.buttons["Backup and Restore"]
        reveal(backup, in: app)
        tap(backup)
        ready(app.navigationBars["Backup and restore"])
        let weekly = app.switches["Weekly backup"].firstMatch
        assertValue("0", of: weekly)
        ready(app.buttons["Export backup"])
        ready(app.buttons["Import backup"])
        capture("backup-weekly-off-light", app)
        tap(weekly)
        ready(app.buttons["Create file…"])
        ready(app.buttons["Use existing file…"])
        capture("backup-weekly-choice-light", app)
        if app.buttons["Cancel"].exists {
            tap(app.buttons["Cancel"])
        } else {
            // A confirmation popover exposes an outside dismissal region in place of Cancel.
            let outside = app.otherElements["PopoverDismissRegion"]
            let popover = app.popovers.firstMatch
            guard outside.exists, popover.exists else { XCTFail("Missing backup dismissal control"); return }
            let bounds = outside.frame, menu = popover.frame
            let above = menu.minY - bounds.minY, below = bounds.maxY - menu.maxY
            let y = above > below ? above / (2 * bounds.height) : 1 - below / (2 * bounds.height)
            guard (0.1...0.9).contains(y) else { XCTFail("No safe popover dismissal area"); return }
            outside.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: y)).tap()
        }
        XCTAssertTrue(app.buttons["Create file…"].waitForNonExistence(timeout: 5))
        assertValue("0", of: weekly)
        XCTAssertFalse(app.buttons["Back up now"].exists)
        tap(app.navigationBars["Backup and restore"].buttons.firstMatch)
        ready(app.navigationBars["Profile"])
    }

    @MainActor func testListAssignmentAndPausedPositionSurviveRelaunch() throws {
        let app = launch(.wave, dark: true)
        defer { app.terminate() }
        try playAndPause(app)
        let saved = try skipForward(app).after
        minimize(app)

        let list = "Evening walks"
        let lists = app.buttons["Library lists"]
        tap(lists)
        ready(app.navigationBars["Lists"])
        XCTAssertEqual(app.buttons["Default"].value as? String, "1 book")
        tap(app.buttons["New list"])
        let field = app.textFields["List name"]
        tap(field)
        let save = app.navigationBars["New list"].buttons["Save"]
        XCTAssertFalse(save.isEnabled)
        field.typeText(list)
        tap(save)
        let choice = app.buttons[list]
        ready(choice)
        XCTAssertEqual(choice.value as? String, "0 books")
        tap(app.navigationBars["Lists"].buttons["Close"])

        tap(app.buttons["Open Listening fixture"])
        ready(app.buttons["Continue listening"])
        tap(app.buttons["Book options"])
        tap(app.buttons["Edit lists"])
        ready(app.navigationBars["Book lists"])
        tap(choice)
        XCTAssertTrue(choice.wait(for: \.isSelected, toEqual: true, timeout: 5))
        capture("book-list-assignment-dark", app)
        tap(app.navigationBars["Book lists"].buttons["Done"])
        ready(app.buttons["Book options"])
        tap(app.navigationBars.buttons.firstMatch)
        tap(lists)
        ready(choice)
        XCTAssertEqual(choice.value as? String, "1 book")
        XCTAssertEqual(app.buttons["Default"].value as? String, "0 books")
        tap(choice)
        ready(lists)
        XCTAssertEqual(lists.value as? String, list)
        ready(app.buttons["Play Listening fixture"])
        tap(app.buttons["Display"])
        tap(app.buttons["Bookshelf"])
        ready(app.staticTexts[list].firstMatch)
        ready(app.buttons["Open Listening fixture"])
        capture("bookshelf-selected-dark", app)

        relaunch(app)
        ready(app.buttons["player-toggle"], timeout: 15)
        XCTAssertEqual(app.buttons["player-toggle"].label, "Play")
        let position = app.sliders["playback-position"]
        ready(position)
        XCTAssertEqual(try XCTUnwrap(elapsed(position)), saved, accuracy: 1)
        minimize(app)
        ready(app.staticTexts[list].firstMatch)
        XCTAssertEqual(lists.value as? String, list)
        XCTAssertEqual(app.buttons["Display"].value as? String, "Bookshelf")
        ready(app.buttons["Open Listening fixture"])
        tap(lists)
        ready(choice)
        XCTAssertTrue(choice.isSelected)
        XCTAssertEqual(choice.value as? String, "1 book")
        tap(app.buttons["Default"])
        ready(app.staticTexts["No books here yet"])
        XCTAssertFalse(app.buttons["Open Listening fixture"].exists)
        tap(app.buttons["Show all books"])
        ready(app.buttons["Open Listening fixture"])
        XCTAssertEqual(lists.value as? String, "All lists")
    }

    @MainActor func testAudioAndMetadataSourcesReorderWithinSectionsAndReset() {
        let app = launch()
        defer { app.terminate() }
        openSources(app)
        let audible = app.switches["source-enabled-audible"].firstMatch
        ready(audible)
        let audio = app.staticTexts.matching(NSPredicate(format: "label ==[c] %@", "Audiobook sources")).firstMatch
        ready(audio)
        XCTAssertLessThan(audio.frame.midY, audible.frame.midY)
        XCTAssertEqual(audible.value as? String, "1")
        tap(audible)
        assertValue("0", of: audible)
        let server = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Audiobookshelf")).firstMatch
        ready(server)
        XCTAssertFalse(app.switches["source-enabled-audiobookshelf"].exists)
        capture("sources-audiobooks-light", app)

        let reorder = app.buttons["Reorder sources"]
        tap(reorder)
        let reset = app.buttons["Reset source order"]
        let move = app.buttons["Move Audible"]
        ready(move)
        XCTAssertFalse(reset.isEnabled)
        assertSourceRank(1, name: "Audible", in: app)
        tap(move)
        tap(app.buttons["Move down"])
        assertSourceRank(2, name: "Audible", in: app)
        XCTAssertTrue(reset.isEnabled)
        capture("sources-reordered-light", app)
        tap(app.navigationBars["Sources"].buttons["Done"])
        let metadata = app.staticTexts.matching(NSPredicate(format: "label ==[c] %@", "Metadata & recommendations")).firstMatch
        reveal(metadata, in: app)
        let recommendations = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "LibraryThing")).firstMatch
        reveal(recommendations, in: app)
        XCTAssertLessThan(metadata.frame.midY, recommendations.frame.midY)
        capture("sources-metadata-light", app)

        relaunch(app)
        openSources(app)
        assertValue("0", of: audible)
        tap(reorder)
        assertSourceRank(2, name: "Audible", in: app)
        tap(reset)
        assertSourceRank(1, name: "Audible", in: app)
        XCTAssertFalse(reset.isEnabled)
        tap(app.navigationBars["Sources"].buttons["Done"])
        assertValue("0", of: audible)
        tap(app.navigationBars["Sources"].buttons.firstMatch)
        ready(app.navigationBars["Profile"])
    }

    @MainActor private func armSecondChapterTimer(_ app: XCUIApplication) {
        tap(app.buttons["Open chapters"], timeout: 20)
        // The M4B lasts only three seconds. Its Files row loads real audio
        // paused, so chapter metadata can arrive without racing end of book.
        let file = app.buttons["book-file-0"]
        ready(app.staticTexts["Added to library"])
        reveal(file, in: app)
        tap(file)
        let toggle = app.buttons["player-toggle"]
        ready(toggle)
        XCTAssertEqual(toggle.label, "Play")
        ready(app.buttons["Chapters, Opening"])
        let timer = app.buttons["Sleep Timer"]
        reveal(timer, in: app)
        XCTAssertEqual(timer.value as? String, "Off")
        tap(timer)
        tap(app.segmentedControls.buttons["End of chapter"])
        let start = app.buttons["sleep-start-chapter"]
        ready(start)
        XCTAssertEqual(start.label, "Stop at End of Chapter")
        let stepper = app.steppers["sleep-chapter-count"]
        let increment = stepper.buttons["sleep-chapter-count-Increment"]
        let decrement = stepper.buttons["sleep-chapter-count-Decrement"]
        XCTAssertTrue(decrement.exists)
        assertValue("1 of 2 chapters", of: stepper)
        // UIKit exposes both adjustable actions as enabled at the bounds.
        // Check their actual effect and ensure neither boundary wraps.
        decrement.tap()
        XCTAssertEqual(start.label, "Stop at End of Chapter")
        assertValue("1 of 2 chapters", of: stepper)
        capture("timer-first-chapter-light", app)
        tap(increment)
        XCTAssertTrue(start.wait(for: \.label, toEqual: "Stop After 2 Chapters", timeout: 5))
        increment.tap()
        XCTAssertEqual(start.label, "Stop After 2 Chapters")
        assertValue("2 of 2 chapters", of: stepper)
        ready(app.staticTexts["After Finale"])
        tap(start)
        ready(timer)
        XCTAssertTrue(["0:03", "0:04"].contains(timer.value as? String ?? ""),
                      "Both chapters should be counted, including any final AAC padding")
    }

    @MainActor func testSecondChapterTimerStopsPlaybackAndReturnsToTheStart() throws {
        let app = launch(.chapters)
        defer { app.terminate() }
        armSecondChapterTimer(app)
        let toggle = app.buttons["player-toggle"]
        tap(toggle)
        // Wait on the destination and the timer result. A short clip can
        // finish before XCTest has observed an intermediate Pause label.
        ready(app.buttons["Chapters, Finale"], timeout: 12)
        XCTAssertTrue(toggle.wait(for: \.label, toEqual: "Play", timeout: 8))
        let finale = try XCTUnwrap(timeline(app.sliders["playback-position"]))
        XCTAssertGreaterThan(finale.duration, 0)
        XCTAssertEqual(finale.elapsed, finale.duration, "The timer must run through the second chapter")
        tap(app.buttons["Sleep Timer"])
        ready(app.staticTexts["Sleep timer finished"])
        ready(app.buttons["Return to Timer Start"])
        capture("timer-expired-at-finale-light", app)
        tap(app.buttons["Return to Timer Start"])
        ready(app.buttons["Chapters, Opening"])
        XCTAssertEqual(timeline(app.sliders["playback-position"])?.elapsed, 0)
        XCTAssertEqual(toggle.label, "Play")
    }

    @MainActor func testSecondChapterTimerTracksTheSelectedBoundaryAndCancels() {
        let app = launch(.chapters)
        defer { app.terminate() }
        armSecondChapterTimer(app)
        let toggle = app.buttons["player-toggle"]
        let timer = app.buttons["Sleep Timer"]
        let start = app.buttons["sleep-start-chapter"]
        tap(timer)
        ready(app.buttons["Cancel Timer"])
        XCTAssertTrue(start.wait(for: \.label, toEqual: "Stop After 2 Chapters", timeout: 5))
        ready(app.staticTexts["After Finale"])
        capture("timer-after-two-chapters-light", app)
        tap(app.navigationBars["Sleep Timer"].buttons["Close"])
        tap(app.buttons["Next Chapter"])
        ready(app.buttons["Chapters, Finale"])
        XCTAssertEqual(toggle.label, "Play")
        XCTAssertFalse(app.buttons["Next Chapter"].isEnabled)
        tap(timer)
        ready(app.buttons["Cancel Timer"])
        ready(app.staticTexts["After Finale"])
        XCTAssertEqual(start.label, "Stop at End of Chapter")
        tap(app.buttons["Cancel Timer"])
        XCTAssertTrue(app.buttons["Cancel Timer"].waitForNonExistence(timeout: 5))
        tap(app.navigationBars["Sleep Timer"].buttons["Close"])
        assertValue("Off", of: timer)
        tap(app.buttons["Chapters, Finale"])
        ready(app.navigationBars["Chapters"])
        let rows = app.collectionViews.buttons
        let first = rows.matching(NSPredicate(format: "label CONTAINS %@", "Opening")).firstMatch
        ready(first)
        let finale = rows.matching(NSPredicate(format: "label CONTAINS %@", "Finale")).firstMatch
        assertValue("Current Chapter", of: finale)
        capture("chapters-current-finale-light", app)
        tap(first)
        ready(app.buttons["Chapters, Opening"])
        XCTAssertEqual(toggle.label, "Play")
    }

    @MainActor func testMeasuredListeningChangesPeriodAcrossProfileAndHistory() throws {
        let app = launch(.wave, dark: true)
        defer { app.terminate() }
        try playAndPause(app)
        let heard = try skipForward(app).before
        minimize(app)
        tap(app.tabBars.buttons["Profile"])

        let period = app.buttons["listening-period"]
        assertValue("Last 7 days", of: period)
        ready(app.staticTexts["Listening per day"])
        let headline = app.descendants(matching: .any).matching(
            NSPredicate(format: "label MATCHES %@", "[1-9][0-9]*s listened")
        ).firstMatch
        ready(headline)
        let measured = try XCTUnwrap(Int(headline.label.prefix(while: \.isNumber)))
        XCTAssertEqual(measured, heard, accuracy: 1, "Seeking must not be counted as listening")
        capture("profile-listening-week-dark", app)
        tap(period)
        tap(app.buttons["Last 30 days"])
        assertValue("Last 30 days", of: period)
        ready(app.staticTexts["Listening per week"])
        tap(app.buttons["listening-history"])
        let history = app.navigationBars["Listening History"]
        ready(history)
        // The profile stays mounted beneath the modal report.
        let report = app.collectionViews.containing(.any, identifier: "listening-calendar").firstMatch
        let reportPeriod = report.buttons["listening-period"]
        assertValue("Last 30 days", of: reportPeriod)
        ready(report.staticTexts["Listening per week"])
        tap(reportPeriod)
        tap(app.buttons["This year"])
        assertValue("This year", of: reportPeriod)
        ready(report.staticTexts["Listening per month"])
        let calendar = app.descendants(matching: .any)["listening-calendar"].firstMatch
        ready(calendar)
        capture("history-calendar-dark", app)
        let hours = app.descendants(matching: .any)["listening-hours"].firstMatch
        reveal(hours, in: app)
        let session = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@",
                                                       "Listening fixture", "Started ")).firstMatch
        reveal(session, in: app)
        XCTAssertTrue(session.label.contains("\(measured)s"))
        capture("history-sessions-dark", app)
        tap(session)
        let events = app.navigationBars["Listening fixture"]
        ready(events)
        ready(app.staticTexts["Skipped forward"])
        ready(app.staticTexts["Paused"])
        tap(events.buttons.firstMatch)
        tap(history.buttons["Done"])
        XCTAssertTrue(history.waitForNonExistence(timeout: 5))
        assertValue("This year", of: period)
        ready(app.staticTexts["Listening per month"])
        tap(app.tabBars.buttons["Library"])
        ready(app.buttons["Open Listening fixture"])
    }

    @MainActor func testPlayerHistoryReturnsToThePositionBeforeASkip() throws {
        let app = launch(.wave)
        defer { app.terminate() }
        try playAndPause(app)
        let paused = try skipForward(app).before
        tap(app.buttons["player-overflow"])
        tap(app.buttons["Listening history"])
        let history = app.navigationBars["Listening History"]
        ready(history)
        ready(app.staticTexts["Skipped forward"])
        ready(app.staticTexts["Paused"])
        let previous = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Return to ")).firstMatch
        ready(previous)
        capture("player-event-history-light", app)
        tap(previous)
        ready(app.staticTexts["Returned to saved position"])
        tap(history.buttons.firstMatch)
        let position = app.sliders["playback-position"]
        ready(position)
        XCTAssertEqual(try XCTUnwrap(elapsed(position)), paused, accuracy: 1)
        XCTAssertEqual(app.buttons["player-toggle"].label, "Play")
    }

    @MainActor func testExpandedPlayerDetailsAndLocalCompanionDismissWithoutResuming() throws {
        let app = launch(.wave)
        defer { app.terminate() }
        try playAndPause(app)
        let position = app.sliders["playback-position"]
        let paused = try XCTUnwrap(elapsed(position))
        let cover = app.buttons["Current Book, Listening fixture"]
        let toggle = app.buttons["player-toggle"]
        let more = app.buttons["player-overflow"]
        ready(cover)
        XCTAssertLessThanOrEqual(cover.frame.maxY, position.frame.minY)
        XCTAssertLessThanOrEqual(position.frame.maxY, toggle.frame.minY)
        capture("player-expanded-light", app)
        let expand = app.buttons["player-expand"]
        // A default element swipe scales to the cover's height. Use the same
        // full-screen gesture before and after reading, beyond the snap threshold.
        func swipeFromCover() {
            let start = cover.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            let end = start.withOffset(CGVector(dx: 0, dy: app.frame.height * 0.35))
            start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.1)
        }
        swipeFromCover()
        ready(expand)
        XCTAssertTrue(toggle.waitForNonExistence(timeout: 5))
        XCTAssertEqual(expand.label, "Open Now Playing, Listening fixture")
        capture("player-library-accessory-light", app)
        tap(expand)
        tap(more)
        tap(app.buttons["Title Details"])
        ready(app.staticTexts["Added to library"])
        ready(app.buttons["Continue listening"])
        tap(app.navigationBars.buttons.firstMatch)
        ready(toggle)
        XCTAssertEqual(toggle.label, "Play")

        tap(more)
        tap(app.buttons["player-companion"])
        ready(app.navigationBars["Companion book"])
        ready(app.scrollViews.containing(.button, identifier: "companion-import").firstMatch.staticTexts["Listening fixture"])
        ready(app.buttons["companion-import"])
        XCTAssertFalse(app.buttons["companion-search"].exists)
        capture("player-local-companion-light", app)
        // This DEBUG-only EPUB goes through the same local import and reader
        // as a file chosen by the listener. Check the page, not just its title.
        tap(app.buttons["companion-sample"])
        tap(app.buttons["companion-contents"], timeout: 15)
        ready(app.navigationBars["Contents"])
        tap(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Afterword")).firstMatch)
        let passage = app.webViews.staticTexts.matching(
            NSPredicate(format: "label CONTAINS %@", "The chart is folded away")
        ).firstMatch
        ready(passage, timeout: 12)
        XCTAssertFalse(app.buttons["companion-next"].isEnabled)
        capture("companion-local-afterword-light", app)
        tap(app.buttons["companion-close"])
        XCTAssertTrue(app.buttons["companion-close"].waitForNonExistence(timeout: 5))
        ready(toggle)
        XCTAssertEqual(toggle.label, "Play")
        XCTAssertEqual(try XCTUnwrap(elapsed(position)), paused)
        swipeFromCover()
        ready(expand)
        ready(app.buttons["Open Listening fixture"])
        XCTAssertTrue(toggle.waitForNonExistence(timeout: 5))
    }

    @MainActor func testPlayerPartialDragsFullSwipesAndBackgroundReturnPreservePause() throws {
        let app = launch(.wave)
        defer { app.terminate() }
        try playAndPause(app)
        let position = app.sliders["playback-position"]
        let paused = try XCTUnwrap(elapsed(position))
        let toggle = app.buttons["player-toggle"]
        let cover = app.buttons["Current Book, Listening fixture"]
        let expand = app.buttons["player-expand"]
        ready(cover)
        let expandedFrame = cover.frame
        minimize(app)

        // Measure the actual travel from the accessory. Slow releases on either
        // side of the snap threshold exercise distance independently of flicks.
        let travel = expand.frame.minY - app.frame.minY
        XCTAssertGreaterThan(travel, 0)
        func drag(_ element: XCUIElement, by fraction: CGFloat) {
            let start = element.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            let end = start.withOffset(CGVector(dx: 0, dy: travel * fraction))
            start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.1)
        }
        drag(expand, by: -0.10)
        ready(expand)
        ready(app.buttons["Open Listening fixture"])
        XCTAssertTrue(toggle.waitForNonExistence(timeout: 5))
        capture("player-partial-drag-back-to-accessory-light", app)

        drag(expand, by: -0.38)
        ready(cover)
        ready(toggle)
        XCTAssertTrue(expand.waitForNonExistence(timeout: 5))
        XCTAssertEqual(toggle.label, "Play")
        XCTAssertTrue(cover.wait(for: \.frame, toEqual: expandedFrame, timeout: 5))
        drag(cover, by: 0.10)
        ready(cover)
        XCTAssertTrue(cover.wait(for: \.frame, toEqual: expandedFrame, timeout: 5))
        XCTAssertEqual(try XCTUnwrap(elapsed(position)), paused)
        capture("player-partial-drag-back-to-expanded-light", app)

        XCUIDevice.shared.press(.home)
        expectation(for: NSPredicate { _, _ in
            app.state == .runningBackground || app.state == .runningBackgroundSuspended
        }, evaluatedWith: app)
        waitForExpectations(timeout: 10)
        app.activate()
        ready(toggle)
        ready(cover)
        XCTAssertEqual(toggle.label, "Play")
        XCTAssertEqual(try XCTUnwrap(elapsed(position)), paused)
        capture("player-background-return-expanded-light", app)
        drag(cover, by: 0.38)
        ready(expand)
        ready(app.buttons["Open Listening fixture"])
        XCTAssertTrue(toggle.waitForNonExistence(timeout: 5))
        tap(expand)
        ready(toggle)
        XCTAssertEqual(toggle.label, "Play")
        XCTAssertEqual(try XCTUnwrap(elapsed(position)), paused)
    }

    /// Verifies the local cover store and visible pixels independently of Photos access.
    @MainActor func testImportedCoverBandsSurviveRelaunchWithoutReseeding() throws {
        let app = launch(.coverBands, forceAppearance: true)
        defer { app.terminate() }
        try playAndPause(app)
        for restored in [false, true] {
            if restored {
                relaunch(app)
                XCTAssertFalse(app.launchArguments.contains { $0.hasPrefix("-seed-") })
            }
            let cover = app.buttons["Current Book, Listening fixture"]
            ready(cover, timeout: 15)
            ready(app.buttons["player-toggle"])
            XCTAssertEqual(app.buttons["player-toggle"].label, "Play")
            expectation(for: NSPredicate { _, _ in
                let frame = cover.frame
                return frame.height > 0 && abs(frame.width / frame.height - 0.8) < 0.01
            }, evaluatedWith: cover)
            waitForExpectations(timeout: 8)
            let image = try XCTUnwrap(cover.screenshot().image.cgImage)
            for channel in 0..<3 {
                let rgb = try swatch(image, x: 0.5, y: (CGFloat(channel) + 0.5) / 3)
                for other in 0..<3 where other != channel {
                    XCTAssertGreaterThan(rgb[channel], rgb[other] + 60, "Band \(channel) RGB \(rgb)")
                }
            }
            capture(restored ? "cover-bands-restored" : "cover-bands-imported", app)
        }
    }

    @MainActor func testLightArtworkGradientTurnsOffAndStaysOffAfterRelaunch() throws {
        try checkArtworkGradient(dark: false)
    }

    @MainActor func testDarkArtworkGradientTurnsOffAndStaysOffAfterRelaunch() throws {
        try checkArtworkGradient(dark: true)
    }

    @MainActor private func checkArtworkGradient(dark: Bool) throws {
        let app = launch(.wave, dark: dark, forceAppearance: true)
        defer { app.terminate() }
        try playAndPause(app)
        let position = app.sliders["playback-position"]
        let paused = try XCTUnwrap(elapsed(position))
        let theme: Theme = dark ? .dark : .light
        let gradient = app.switches["player-artwork-gradient"].firstMatch
        try checkBackground(app, theme: theme, tinted: true)
        minimize(app)
        openDisplay(app)
        assertValue("1", of: gradient)
        tap(gradient)
        assertValue("0", of: gradient)
        capture("display-gradient-off-" + theme.rawValue, app)
        tap(app.buttons["player-expand"])
        ready(app.buttons["player-toggle"])
        try checkBackground(app, theme: theme, tinted: false)

        relaunch(app)
        ready(app.buttons["player-toggle"], timeout: 15)
        XCTAssertEqual(app.buttons["player-toggle"].label, "Play")
        XCTAssertEqual(try XCTUnwrap(elapsed(position)), paused, accuracy: 1)
        try checkBackground(app, theme: theme, tinted: false, restored: true)
        minimize(app)
        openDisplay(app)
        assertValue("0", of: gradient)
    }

    @MainActor func testPureBlackLargeCoverAndReturnToDisplaySettings() throws {
        let app = launch(.wave)
        defer { app.terminate() }
        try playAndPause(app)
        let cover = app.buttons["Current Book, Listening fixture"]
        ready(cover)
        let initialHeight = cover.frame.height
        let displayedTitle = app.staticTexts["player-display-title"]
        ready(displayedTitle)
        XCTAssertEqual(displayedTitle.label, "Listening fixture")
        minimize(app)
        openDisplay(app)
        let metadata = app.switches["Show title and author"].firstMatch
        let gradient = app.switches["player-artwork-gradient"].firstMatch
        assertValue("1", of: metadata)
        tap(metadata)
        assertValue("0", of: metadata)
        let appearance = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Appearance")).firstMatch
        reveal(appearance, in: app)
        tap(appearance)
        tap(app.buttons["Pure black (OLED)"])
        assertOLED(appearance)
        assertValue("1", of: gradient)
        let explanation = "Pure black keeps the background solid."
        XCTAssertTrue(gradient.label.contains(explanation) || app.staticTexts[explanation].exists)
        ready(app.navigationBars["Storage and Display"])
        let profile = app.tabBars.buttons["Profile"]
        XCTAssertTrue(profile.isSelected || profile.wait(for: \.isSelected, toEqual: true, timeout: 5))
        waitForSettledBars(app)
        try checkTabBar(app, dark: true, name: "display-pure-black")
        try checkDisplayTitle(app, choice: "Pure black (OLED)")
        tap(app.buttons["player-expand"])
        ready(cover)
        ready(app.buttons["player-toggle"])
        XCTAssertGreaterThan(cover.frame.height, initialHeight)
        XCTAssertFalse(displayedTitle.exists)
        XCTAssertLessThanOrEqual(cover.frame.maxY, app.sliders["playback-position"].frame.minY)
        try checkBackground(app, theme: .oled, tinted: false)
        minimize(app)
        ready(app.navigationBars["Storage and Display"])
        assertOLED(appearance)
        assertValue("0", of: metadata)
        tap(app.navigationBars["Storage and Display"].buttons.firstMatch)
        ready(app.navigationBars["Profile"])
        ready(app.buttons["player-expand"])
        waitForSettledBars(app)
        try checkTabBar(app, dark: true, name: "profile-accessory-after-pure-black")

        relaunch(app)
        ready(app.buttons["player-toggle"], timeout: 15)
        try checkBackground(app, theme: .oled, tinted: false, restored: true)
        XCTAssertGreaterThan(cover.frame.height, initialHeight)
        XCTAssertFalse(displayedTitle.exists)
        minimize(app)
        openDisplay(app)
        assertOLED(appearance)
        assertValue("0", of: metadata)
        assertValue("1", of: gradient)
        for choice in ["Light", "System"] {
            reveal(appearance, in: app)
            tap(appearance)
            tap(app.buttons[choice])
            assertValue(choice, of: appearance)
            ready(app.navigationBars["Storage and Display"])
            ready(app.buttons["player-expand"])
            waitForSettledBars(app)
            if choice == "Light" { try checkTabBar(app, dark: false, name: "display-light-after-pure-black") }
            else { capture("display-system-after-light", app) }
            try checkDisplayTitle(app, choice: choice)
        }
    }

    /// A picker can resolve to the correct theme while the inline navigation
    /// title still uses the previous theme's foreground. Exclude the toolbar
    /// buttons and use the 2nd/98th percentiles to ignore stray antialiasing.
    @MainActor private func checkDisplayTitle(_ app: XCUIApplication, choice: String) throws {
        let bar = app.navigationBars["Storage and Display"]
        ready(bar)
        let image = try XCTUnwrap(bar.screenshot().image.cgImage)
        let bounds = CGRect(x: 0, y: 0, width: image.width, height: image.height)
        let title = try XCTUnwrap(image.cropping(to: bounds.insetBy(dx: bounds.width * 0.25,
                                                                     dy: bounds.height * 0.20).integral))
        let space = try XCTUnwrap(CGColorSpace(name: CGColorSpace.sRGB))
        let context = try XCTUnwrap(CGContext(data: nil, width: title.width, height: title.height,
            bitsPerComponent: 8, bytesPerRow: 4 * title.width, space: space,
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue))
        context.draw(title, in: CGRect(x: 0, y: 0, width: title.width, height: title.height))
        let rgba = try XCTUnwrap(context.data?.assumingMemoryBound(to: UInt8.self))
        func linear(_ v: UInt8) -> Double {
            let c = Double(v) / 255
            return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
        }
        var samples: [Double] = []
        withExtendedLifetime(context) {
            for i in stride(from: 0, to: title.width * title.height * 4, by: 4) {
                let red = 0.2126 * linear(rgba[i])
                let green = 0.7152 * linear(rgba[i + 1])
                let blue = 0.0722 * linear(rgba[i + 2])
                samples.append(red + green + blue)
            }
        }
        samples.sort()
        let edge = samples.count / 50
        let ratio = (samples[samples.count - edge - 1] + 0.05) / (samples[edge] + 0.05)
        XCTAssertGreaterThanOrEqual(ratio, 4.5, "Storage and Display title contrast after choosing \(choice)")
    }

    /// Sample the inactive Library tab away from the glyph and label. The glass
    /// should follow the app's chosen appearance even when the OS uses another.
    @MainActor private func checkTabBar(_ app: XCUIApplication, dark: Bool, name: String) throws {
        let tab = app.tabBars.buttons["Library"]
        ready(tab)
        let screen = app.frame
        let rect = tab.frame
        XCTAssertTrue(screen.contains(rect))
        let shot = capture(name, app)
        let image = try XCTUnwrap(shot.image.cgImage)
        let patch = try swatch(image, x: (rect.minX + rect.width * 0.22 - screen.minX) / screen.width,
                              y: (rect.midY - screen.minY) / screen.height)
        XCTAssertTrue(dark ? patch.allSatisfy { $0 < 130 } : patch.allSatisfy { $0 > 135 },
                      "Unexpected inactive tab backdrop \(patch) in \(name)")
    }

    @MainActor private func openDisplay(_ app: XCUIApplication) {
        tap(app.tabBars.buttons["Profile"])
        ready(app.navigationBars["Profile"])
        let settings = app.buttons["Storage and Display"]
        reveal(settings, in: app)
        tap(settings)
        ready(app.navigationBars["Storage and Display"])
    }

    @MainActor private func assertOLED(_ picker: XCUIElement,
                                       file: StaticString = #filePath, line: UInt = #line) {
        ready(picker, file: file, line: line)
        // A native menu picker exposes its selected item in either its label or value.
        let selected = NSPredicate(format: "value == %@ OR label CONTAINS %@", "Pure black (OLED)", "Pure black (OLED)")
        if selected.evaluate(with: picker) { return }
        let match = XCTNSPredicateExpectation(predicate: selected, object: picker)
        XCTAssertEqual(XCTWaiter.wait(for: [match], timeout: 5), .completed, file: file, line: line)
    }

    private enum Theme: String { case light, dark, oled = "pure-black" }

    @MainActor private func checkBackground(_ app: XCUIApplication, theme: Theme, tinted: Bool,
                                           restored: Bool = false, file: StaticString = #filePath,
                                           line: UInt = #line) throws {
        let cover = app.buttons["Current Book, Listening fixture"]
        ready(cover)
        // The saved jacket is 4:5. Wait for it to replace the 3:4 placeholder,
        // especially when the app restores the player before decoding artwork.
        expectation(for: NSPredicate { _, _ in
            let frame = cover.frame
            return frame.height > 0 && abs(frame.width / frame.height - 0.8) < 0.01
        }, evaluatedWith: cover)
        waitForExpectations(timeout: 8)
        let style = theme == .oled ? "large-cover" : (tinted ? "gradient-on" : "gradient-off")
        let name = "player-" + style + "-" + theme.rawValue + (restored ? "-restored" : "")
        let shot = capture(name, app)
        let image = try XCTUnwrap(shot.image.cgImage)

        // The left margin is clear of the cover, labels and transport buttons.
        // The gradient ends above the lower sample. Compare colors in the same
        // screenshot so device scaling and small palette changes do not matter.
        let top = try swatch(image, x: 0.025, y: 0.25)
        let base = try swatch(image, x: 0.025, y: 0.86)
        let evidence = "\(name) RGB at top \(top), base \(base)"
        switch theme {
        case .light: XCTAssertTrue(base.allSatisfy { $0 > 175 }, evidence, file: file, line: line)
        case .dark: XCTAssertTrue(base.allSatisfy { (8...100).contains($0) }, evidence, file: file, line: line)
        case .oled: XCTAssertTrue(base.allSatisfy { $0 < 5 }, evidence, file: file, line: line)
        }
        if tinted {
            // The seed is blue. A warm fallback tint must fail this comparison.
            XCTAssertGreaterThan(top[2] - top[0], base[2] - base[0] + 10, evidence, file: file, line: line)
        } else {
            for (a, b) in zip(top, base) {
                XCTAssertEqual(a, b, accuracy: 4, evidence, file: file, line: line)
            }
        }
    }

    private func swatch(_ image: CGImage, x: CGFloat, y: CGFloat) throws -> [Int] {
        let rect = CGRect(x: CGFloat(image.width) * x, y: CGFloat(image.height) * y, width: 4, height: 4).integral
        let patch = try XCTUnwrap(image.cropping(to: rect))
        let space = try XCTUnwrap(CGColorSpace(name: CGColorSpace.sRGB))
        let context = try XCTUnwrap(CGContext(data: nil, width: 1, height: 1, bitsPerComponent: 8,
                                              bytesPerRow: 4, space: space,
                                              bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue |
                                                  CGBitmapInfo.byteOrder32Big.rawValue))
        context.interpolationQuality = .high
        context.draw(patch, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        let rgb = try XCTUnwrap(context.data?.assumingMemoryBound(to: UInt8.self))
        return withExtendedLifetime(context) { [Int(rgb[0]), Int(rgb[1]), Int(rgb[2])] }
    }

    @MainActor private func launch(_ fixture: Fixture? = nil, dark: Bool = false, showSetup: Bool = false,
                                   nativeSources: Bool = false, forceAppearance: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-AppleInterfaceStyle", dark ? "Dark" : "Light"]
        // System appearance arguments can be ignored by a simulator. Select the
        // same app preference as Display without locking the OLED setting test.
        if dark || forceAppearance { app.launchArguments += ["-appearance", dark ? "dark" : "light"] }
        if !nativeSources { app.launchArguments.append("-source-fixtures") }
        if let fixture { app.launchArguments += fixture.arguments }
        app.launch()
        if !showSetup {
            tap(app.buttons["Skip setup"], timeout: 15)
            ready(app.tabBars.buttons["Library"])
        }
        return app
    }

    @MainActor private func relaunch(_ app: XCUIApplication, importing fixture: Fixture? = nil) {
        app.terminate()
        app.launchArguments.removeAll { $0.hasPrefix("-seed-") }
        if let fixture { app.launchArguments += fixture.arguments }
        app.launch()
    }

    @MainActor private func openSources(_ app: XCUIApplication) {
        tap(app.tabBars.buttons["Profile"])
        ready(app.navigationBars["Profile"])
        let manage = app.buttons["Manage Sources"]
        reveal(manage, in: app)
        tap(manage)
        ready(app.navigationBars["Sources"])
    }

    @MainActor private func assertSourceRank(_ rank: Int, name: String, in app: XCUIApplication,
                                            file: StaticString = #filePath, line: UInt = #line) {
        let row = app.staticTexts.matching(NSPredicate(format: "label == %@ AND value BEGINSWITH %@", name, "\(rank) of ")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 5), "Expected \(name) at position \(rank)", file: file, line: line)
    }

    @MainActor private func playAndPause(_ app: XCUIApplication) throws {
        tap(app.buttons["Play Listening fixture"], timeout: 20)
        let toggle = app.buttons["player-toggle"]
        ready(toggle)
        XCTAssertTrue(toggle.wait(for: \.label, toEqual: "Pause", timeout: 8))
        let position = app.sliders["playback-position"]
        ready(position)
        let before = try XCTUnwrap(elapsed(position))
        waitForProgress(position, past: before + 1)
        tap(toggle)
        XCTAssertTrue(toggle.wait(for: \.label, toEqual: "Play", timeout: 5))
        XCTAssertGreaterThan(try XCTUnwrap(elapsed(position)), before)
    }

    @MainActor private func skipForward(_ app: XCUIApplication) throws -> (before: Int, after: Int) {
        let position = app.sliders["playback-position"]
        let before = try XCTUnwrap(elapsed(position))
        tap(app.buttons["Forward 30 seconds"])
        waitForProgress(position, past: before)
        let after = try XCTUnwrap(elapsed(position))
        XCTAssertEqual(after, before + 30, accuracy: 1)
        XCTAssertEqual(app.buttons["player-toggle"].label, "Play")
        return (before, after)
    }

    @MainActor private func minimize(_ app: XCUIApplication) {
        tap(app.buttons["player-collapse"])
        ready(app.buttons["player-expand"])
        XCTAssertTrue(app.buttons["player-toggle"].waitForNonExistence(timeout: 5))
    }

    @MainActor private func timeline(_ slider: XCUIElement) -> (elapsed: Int, duration: Int)? {
        func seconds(_ clock: String) -> Int? {
            let parts = clock.split(separator: ":")
            guard parts.count == 2, let minutes = Int(parts[0]), let seconds = Int(parts[1]),
                  (0..<60).contains(minutes), (0..<60).contains(seconds) else { return nil }
            return minutes * 60 + seconds
        }
        guard let value = slider.value as? String else { return nil }
        let clocks = value.components(separatedBy: " of ")
        guard clocks.count == 2, let elapsed = seconds(clocks[0]), let duration = seconds(clocks[1]),
              (0...duration).contains(elapsed) else { return nil }
        return (elapsed, duration)
    }

    @MainActor private func elapsed(_ slider: XCUIElement) -> Int? {
        guard let progress = timeline(slider), progress.duration == 90 else { return nil }
        return progress.elapsed
    }

    @MainActor private func waitForProgress(_ slider: XCUIElement, past seconds: Int) {
        let advanced = NSPredicate { _, _ in
            guard let value = self.elapsed(slider) else { return false }
            return value > seconds
        }
        expectation(for: advanced, evaluatedWith: slider)
        waitForExpectations(timeout: 10)
    }

    @MainActor private func assertValue(_ value: String, of element: XCUIElement,
                                       file: StaticString = #filePath, line: UInt = #line) {
        ready(element, file: file, line: line)
        if element.value as? String == value { return }
        let match = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", value), object: element)
        XCTAssertEqual(XCTWaiter.wait(for: [match], timeout: 5), .completed,
                       "Expected \(value), got \(String(describing: element.value))", file: file, line: line)
    }

    @MainActor private func ready(_ element: XCUIElement, timeout: TimeInterval = 8,
                                  file: StaticString = #filePath, line: UInt = #line) {
        guard element.exists || element.waitForExistence(timeout: timeout) else {
            XCTFail("Missing: \(element)", file: file, line: line)
            return
        }
        // A heading can be visually present without offering a tap target.
        if element.elementType == .staticText {
            let viewport = XCUIApplication().frame
            let visible = NSPredicate { _, _ in
                element.exists && !element.frame.intersection(viewport).isEmpty
            }
            if visible.evaluate(with: element) { return }
            let match = XCTNSPredicateExpectation(predicate: visible, object: element)
            XCTAssertEqual(XCTWaiter.wait(for: [match], timeout: timeout), .completed,
                           "Outside viewport: \(element)", file: file, line: line)
        } else {
            XCTAssertTrue(element.isHittable || element.wait(for: \.isHittable, toEqual: true, timeout: timeout),
                          "Not hittable: \(element)", file: file, line: line)
        }
    }

    @MainActor private func tap(_ element: XCUIElement, timeout: TimeInterval = 8,
                                file: StaticString = #filePath, line: UInt = #line) {
        ready(element, timeout: timeout, file: file, line: line)
        XCTAssertTrue(element.isEnabled || element.wait(for: \.isEnabled, toEqual: true, timeout: timeout), file: file, line: line)
        if element.elementType == .switch {
            // SwiftUI Forms expose the label row and the actual switch.
            let control = element.switches.firstMatch
            if control.exists && control.isHittable {
                control.tap()
                return
            }
        }
        element.tap()
    }

    @MainActor private func reveal(_ element: XCUIElement, in app: XCUIApplication,
                                   file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<5 {
            if element.exists {
                if element.elementType == .staticText {
                    if !element.frame.intersection(app.frame).isEmpty { return }
                } else if element.isHittable { return }
            }
            app.swipeUp(velocity: .slow)
        }
        ready(element, file: file, line: line)
    }

    @discardableResult
    @MainActor private func capture(_ name: String, _ app: XCUIApplication) -> XCUIScreenshot {
        let shot = app.screenshot()
        saveLiveCapture(shot, name: "parity-" + name)
        let image = XCTAttachment(screenshot: shot)
        image.name = "parity-" + name
        image.lifetime = .keepAlways
        add(image)
        return shot
    }
}
