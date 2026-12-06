import XCTest
import AVFoundation
@testable import MyAudiobooks

@MainActor private final class RemoteContractSource: RemoteAudioAssetSource {
    let asset=AVURLAsset(url:URL(string:"https://example.org/never-loaded.m4b")!)
    let durationSeconds:Double=30
    let identity="opaque-fixture"
    var isValid=true
    func invalidate(){isValid=false;asset.cancelLoading()}
}
@MainActor final class RemotePlaybackContractsTests: XCTestCase {
    func testInvalidTracksNeverAskProviderOrCreateRenderer() async throws {
        let suite="RemoteContract."+UUID().uuidString,defaults=UserDefaults(suiteName:suite)!
        defer{defaults.removePersistentDomain(forName:suite)}
        let player=PlaybackService(defaults:defaults);var calls=0
        do {try await player.loadRemote(bookID:"a",title:"A",tracks:[.init(title:"Bad",duration:.nan)]) {_ in calls+=1;return RemoteContractSource()};XCTFail("Invalid metadata")} catch {}
        XCTAssertEqual(calls,0);XCTAssertFalse(player.isProviderStreaming);XCTAssertFalse(player.isPlaying)
    }
    func testLateAuthorizedAssetCannotReplaceStoppedSelection() async throws {
        let suite="RemoteContract."+UUID().uuidString,defaults=UserDefaults(suiteName:suite)!
        defer{defaults.removePersistentDomain(forName:suite)}
        let player=PlaybackService(defaults:defaults),source=RemoteContractSource()
        var waiting:CheckedContinuation<RemoteContractSource,Never>?
        let task=Task {try await player.loadRemote(bookID:"a",title:"A",tracks:[.init(title:"One",duration:30)]) {_ in await withCheckedContinuation{waiting=$0}}}
        for _ in 0..<100 {if waiting != nil{break};await Task.yield()}
        XCTAssertNotNil(waiting);player.stop();waiting?.resume(returning:source)
        do {try await task.value;XCTFail("Stopped generation must win")} catch {}
        XCTAssertFalse(source.isValid);XCTAssertFalse(player.isProviderStreaming);XCTAssertNil(player.currentBookID)
    }
}
