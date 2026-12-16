import XCTest
@testable import MyAudiobooks

@MainActor final class SideStoreUpdateTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private let notes = "Remember playback speed.\nResume from your last bookmark."

    private func feed(_ version: String = "0.10.0", fields: [String: Any] = [:],
                      bundle: String = "app.mybooks.ios", sourceURL: String = "https://kvekk.no/ios/source.json") throws -> Data {
        var item: [String: Any] = [
            "version": version, "date": "2026-01-12T11:30:00Z", "minOSVersion": "26.0",
            "localizedDescription": notes, "sha256": String(repeating: "d", count: 64), "size": 12345,
            "downloadURL": "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/ios-v\(version)/Kvekk-iOS-\(version)-42.ipa"
        ]
        item.merge(fields) { _, value in value }
        let app: [String: Any] = ["name": "Kvekk", "bundleIdentifier": bundle, "versions": [item]]
        let source: [String: Any] = ["name": "Kvekk", "identifier": "no.kvekk.sidestore", "sourceURL": sourceURL, "apps": [app]]
        return try JSONSerialization.data(withJSONObject: source)
    }

    func testStableVersionAndRealNotesOnlyWhenNewer() throws {
        let data = try feed()
        XCTAssertEqual(SideStoreUpdates.status(data: data, installed: "0.9.99", now: now),
                       .newer(SideStoreRelease(version: "0.10.0", notes: notes)))
        for installed in ["0.10.0", "1.0.0"] {
            XCTAssertEqual(SideStoreUpdates.status(data: data, installed: installed, now: now), .current)
        }
        XCTAssertEqual(SideStoreUpdates.status(data: data, installed: "Development", now: now), .unavailable)
        XCTAssertEqual(SideStoreUpdates.status(data: nil, installed: "0.9.0", now: now), .unpublished)
        XCTAssertEqual(SideStoreUpdates.setupURL.absoluteString, "https://kvekk.no/ios/")
    }

    func testRejectsUnexpectedSourcesPrereleasesAndMalformedMetadata() throws {
        var cases = try ["1.2", "1.2.3-rc1", "1.02.3", "1.2.3+1", "1.2.3.4", "-1.2.3"].map { try feed($0) }
        let badFields: [[String: Any]] = [
            ["downloadURL": "https://other.example/Kvekk.ipa"], ["downloadURL": "https://kvekk.no/ios/"],
            ["draft": true], ["prerelease": true], ["beta": true],
            ["size": 0], ["sha256": "fake"], ["buildVersion": "1"], ["minOSVersion": "27.0"],
            ["date": "2099-01-01T00:00:00Z"], ["date": "yesterday"], ["localizedDescription": " \n "],
            ["localizedDescription": String(repeating: "a", count: 4097)]
        ]
        cases += try badFields.map { try feed(fields: $0) }
        cases += [try feed(bundle: "other"), try feed(sourceURL: "https://other.example/source.json"),
                  Data("{}".utf8), Data(repeating: 32, count: SideStoreUpdates.maximumSize + 1)]
        for data in cases {
            XCTAssertEqual(SideStoreUpdates.status(data: data, installed: "0.9.0", now: now), .unavailable)
        }
    }

    func testOnlyMarkedPackagesAndExplicitIsolatedFixturesAreEligible() {
        let qa = ["-qa-library", UUID().uuidString]
        XCTAssertEqual(SideStoreChannel.resolve(arguments: [], packaged: false), .disabled)
        XCTAssertEqual(SideStoreChannel.resolve(arguments: [], packaged: true), .sidestore)
        XCTAssertEqual(SideStoreChannel.resolve(arguments: qa, packaged: true), .disabled)
        XCTAssertEqual(SideStoreChannel.resolve(arguments: ["-qa-sidestore-update", "newer"], packaged: true), .disabled)
        XCTAssertEqual(SideStoreChannel.resolve(arguments: ["-qa-library", "bad", "-qa-sidestore-update", "newer"],
                                                 packaged: true), .disabled)
        #if DEBUG
        XCTAssertEqual(SideStoreChannel.resolve(arguments: qa + ["-qa-sidestore-update", "newer"],
                                                 packaged: false), .fixture(.newer))
        #endif
    }

    func testOptInForegroundThrottleAndManualBypass() async throws {
        let suite = "app.mybooks.qa.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        XCTAssertFalse(defaults.bool(forKey: SideStoreUpdates.preferenceKey))
        var calls = 0
        let data = try feed()
        func check(_ manual: Bool = false, enabled: Bool = true, active: Bool = true,
                   channel: SideStoreChannel = .sidestore, seconds: TimeInterval = 0) async -> SideStoreUpdateStatus {
            await SideStoreUpdates.check(manual: manual, enabled: enabled, active: active, defaults: defaults,
                                         channel: channel, installed: "0.9.0", now: now.addingTimeInterval(seconds)) {
                calls += 1
                return data
            }
        }
        let optedOut = await check(enabled: false)
        let background = await check(active: false)
        let wrongChannel = await check(true, channel: .disabled)
        XCTAssertEqual([optedOut, background, wrongChannel], [.idle, .idle, .idle])
        #if DEBUG
        let synthetic = await check(channel: .fixture(.newer))
        let current = await check(true, channel: .fixture(.current))
        let missing = await check(true, channel: .fixture(.unavailable))
        XCTAssertEqual(synthetic.release?.version, "9.9.9")
        XCTAssertEqual(current, .current)
        XCTAssertEqual(missing, .unpublished)
        #endif
        XCTAssertEqual(calls, 0)
        let first = await check()
        let cached = await check(seconds: 30)
        XCTAssertEqual(first.release?.notes, notes)
        XCTAssertEqual(first, cached)
        XCTAssertEqual(calls, 1)
        let manual = await check(true, enabled: false, seconds: 60)
        XCTAssertEqual(first, manual)
        XCTAssertEqual(calls, 2)
        _ = await check(seconds: 60 + SideStoreUpdates.interval)
        XCTAssertEqual(calls, 3)
        XCTAssertFalse(defaults.bool(forKey: SideStoreUpdates.preferenceKey))
    }

    func testNoNoticeOnMissingFeedOrNetworkFailure() async throws {
        let suite = "app.mybooks.qa.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let missing = await SideStoreUpdates.check(manual: true, enabled: false, active: true, defaults: defaults,
                                                  channel: .sidestore, installed: "0.9.0", now: now) { nil }
        XCTAssertEqual(missing, .unpublished)
        XCTAssertNil(missing.release)
        let cached = await SideStoreUpdates.check(manual: false, enabled: true, active: true, defaults: defaults,
                                                 channel: .sidestore, installed: "0.9.0", now: now) {
            XCTFail("Absent feed should be throttled")
            return nil
        }
        XCTAssertEqual(cached, .unpublished)
        let failed = await SideStoreUpdates.check(manual: true, enabled: false, active: true, defaults: defaults,
                                                 channel: .sidestore, installed: "0.9.0", now: now) {
            throw URLError(.notConnectedToInternet)
        }
        XCTAssertEqual(failed, .unavailable)
        XCTAssertNil(failed.release)
    }
}
