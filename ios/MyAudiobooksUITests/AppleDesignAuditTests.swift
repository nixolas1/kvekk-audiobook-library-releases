import XCTest

/// These are hosted UI gates; compiling them or running the standalone unit host is not a pass.
final class AppleDesignAuditTests: XCTestCase {
    @MainActor private func audit(_ app: XCUIApplication, screen: String) throws {
        try app.performAccessibilityAudit { issue in
            let element = issue.element
            if let element, element.exists {
                print("Accessibility audit [\(screen)] \(issue.compactDescription), \(element.label) [\(element.identifier)]")
            }
            return false
        }
    }
    @MainActor private func inspectProfile(largestText: Bool) throws {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures"]
        if largestText {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        }
        app.launch()
        defer { app.terminate() }
        let skip = app.buttons["Skip setup"]
        if skip.exists || skip.waitForExistence(timeout: 5) { skip.tap() }
        let profile = app.tabBars.buttons["Profile"]
        XCTAssertTrue(profile.waitForExistence(timeout: 10))
        profile.tap()
        XCTAssertTrue(app.navigationBars["Profile"].waitForExistence(timeout: 5))
        try audit(app, screen: "Profile")
        let storage = app.buttons["Storage and Display"]
        for _ in 0..<5 {
            if storage.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(storage.isHittable)
        storage.tap()
        XCTAssertTrue(app.navigationBars["Storage and Display"].waitForExistence(timeout: 5))
        let metadata = app.switches["Show title and author"].firstMatch
        XCTAssertTrue(metadata.exists)
        XCTAssertEqual(metadata.value as? String, "1")
        XCTAssertTrue(app.buttons["Choose Audio Folder"].exists)
        let importFolder = app.buttons["Import Books from This Folder"]
        for _ in 0..<4 {
            if importFolder.exists { break }
            app.swipeUp()
        }
        XCTAssertTrue(importFolder.exists)
        XCTAssertFalse(importFolder.isEnabled)
        try audit(app, screen: "Storage and Display")
        let image = XCTAttachment(screenshot: app.screenshot())
        image.name = largestText ? "apple-storage-ax5" : "apple-storage-default"
        image.lifetime = .keepAlways
        add(image)
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Profile"].waitForExistence(timeout: 5))
    }

    @MainActor func testNativeProfileAndStorageAccessibility() throws {
        try inspectProfile(largestText: false)
    }

    @MainActor func testNativeProfileAndStorageLargestAccessibilityText() throws {
        try inspectProfile(largestText: true)
    }
}
