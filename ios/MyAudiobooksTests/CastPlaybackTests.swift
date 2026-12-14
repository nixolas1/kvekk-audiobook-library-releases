import Network
import XCTest
@testable import MyAudiobooks

final class CastMediaAuthorityTests: XCTestCase {
    private func fixture() throws -> (URL, CastAuthorizedMedia) {
        let root=URL.temporaryDirectory.appending(path:UUID().uuidString);try FileManager.default.createDirectory(at:root,withIntermediateDirectories:true)
        addTeardownBlock {try? FileManager.default.removeItem(at:root)}
        let file=root.appending(path:"approved.wav");try Data((0..<100).map{UInt8($0)}).write(to:file)
        return (file,try CastAuthorizedMedia(url:file))
    }
    func testBoundedGetHeadRangeAndInvalidRequestsNeverExposeOtherPaths() throws {
        let (_,asset)=try fixture();let path="/secret/current"
        func reply(_ method:String="GET",_ target:String="/secret/current",_ range:String?=nil)->CastHTTPReply {
            CastHTTPRequest.reply("\(method) \(target) HTTP/1.1\r\nHost: localhost\r\n"+(range.map{"Range: \($0)\r\n"} ?? "")+"\r\n",expectedPath:path,media:asset)
        }
        XCTAssertEqual(reply().status,200);XCTAssertEqual(reply().count,100)
        XCTAssertTrue(reply("HEAD").head);XCTAssertEqual(reply("HEAD").headers["Content-Length"],"100")
        XCTAssertEqual(reply("GET",path,"bytes=10-19").count,10);XCTAssertEqual(reply("GET",path,"bytes=10-19").offset,10)
        XCTAssertEqual(reply("GET",path,"bytes=-5").offset,95);XCTAssertEqual(reply("GET",path,"bytes=99-").count,1)
        XCTAssertEqual(reply("GET",path,"bytes=100-").status,416);XCTAssertEqual(reply("GET",path,"bytes=100-").headers["Content-Range"],"bytes */100")
        XCTAssertEqual(reply("GET",path,"bytes=0-1,3-4").status,416)
        for target in ["/","/secret/../approved.wav","/secret/%2e%2e/approved.wav","/wrong/current",path+"?token=x"] {XCTAssertEqual(reply("GET",target).status,404)}
        XCTAssertEqual(reply("POST").status,405)
    }
    func testReplacementAndSymlinkRevokeFileAuthority() throws {
        let (url,asset)=try fixture();try Data([1,2,3]).write(to:url)
        XCTAssertFalse(asset.isCurrent())
        let link=url.deletingLastPathComponent().appending(path:"linked.wav");try FileManager.default.createSymbolicLink(at:link,withDestinationURL:url)
        XCTAssertThrowsError(try CastAuthorizedMedia(url:link))
        XCTAssertThrowsError(try CastAuthorizedMedia(url:URL(string:"https://example.org/token.mp3")!))
    }
    func testIdleHeadersYieldToReceiverWithoutEvictingAuthorizedStreams() throws {
        let (_, asset) = try fixture()
        var pending = CastPendingHeaders()
        let idle = (0..<8).map { _ in UUID() }
        for (index, id) in idle.enumerated() {
            let peer = NWEndpoint.Host("192.168.0.\(index + 1)")
            XCTAssertTrue(pending.admit(id, peer: peer, connections: index).accepted)
        }
        let receiver = UUID()
        let result = pending.admit(receiver, peer: "192.168.0.10", connections: 8)
        XCTAssertTrue(result.accepted)
        XCTAssertEqual(result.evicted, idle.first)
        XCTAssertTrue(pending.contains(receiver))
        let reply = CastHTTPRequest.reply("GET /selected HTTP/1.1\r\nHost: receiver\r\n\r\n",
                                          expectedPath: "/selected", media: asset)
        XCTAssertEqual(reply.status, 200)
        XCTAssertEqual(reply.count, 100)
        pending.remove(receiver)
        for id in idle { pending.remove(id) }
        XCTAssertFalse(pending.admit(UUID(), peer: "192.168.0.11", connections: 8).accepted)
    }

    func testIdlePeerReplacesItsOwnOldestConnection() {
        var pending = CastPendingHeaders()
        let first = UUID()
        XCTAssertTrue(pending.admit(first, peer: "192.168.1.1", connections: 0).accepted)
        XCTAssertTrue(pending.admit(UUID(), peer: "192.168.1.1", connections: 1).accepted)
        XCTAssertEqual(pending.admit(UUID(), peer: "192.168.1.1", connections: 2).evicted, first)
        XCTAssertTrue(pending.admit(UUID(), peer: "192.168.1.2", connections: 2).accepted)
    }
    func testRealLoopbackHTTPOnlyApprovedTrackAndRevokedTokens() async throws {
        let (url,asset)=try fixture();let server=CastHTTPServer(addressProvider:{"127.0.0.1"},interfaceType:nil)
        defer{server.stop()};try await server.start();let address=try server.authorize(asset)
        let session=URLSession(configuration:.ephemeral);defer{session.invalidateAndCancel()}
        let (data,response)=try await session.data(from:address)
        XCTAssertEqual((response as? HTTPURLResponse)?.statusCode,200);XCTAssertEqual(data,try Data(contentsOf:url))
        var request=URLRequest(url:address);request.setValue("bytes=30-39",forHTTPHeaderField:"Range")
        let (part,partial)=try await session.data(for:request)
        XCTAssertEqual((partial as? HTTPURLResponse)?.statusCode,206);XCTAssertEqual(part,Data((30..<40).map{UInt8($0)}))
        request.httpMethod="HEAD";request.setValue(nil,forHTTPHeaderField:"Range")
        let (empty,head)=try await session.data(for:request);XCTAssertTrue(empty.isEmpty);XCTAssertEqual((head as? HTTPURLResponse)?.statusCode,200)
        let next=try server.authorize(asset);XCTAssertNotEqual(next,address)
        let (_,stale)=try await session.data(from:address);XCTAssertEqual((stale as? HTTPURLResponse)?.statusCode,404)
        server.revoke();let (_,revoked)=try await session.data(from:next);XCTAssertEqual((revoked as? HTTPURLResponse)?.statusCode,404)
    }
}
final class CastPlaybackHandoffTests: XCTestCase {
    func testReceiverConfirmationGenerationSeekAndDisconnectReturnPaused() {
        var handoff=CastPlaybackHandoff();let initial=CastPlaybackPoint(bookID:"a",track:1,position:12,playing:true)
        let generation=handoff.begin(initial)
        XCTAssertTrue(handoff.receive(.init(bookID:"a",track:1,position:18,playing:true),generation:generation))
        XCTAssertFalse(handoff.receive(.init(bookID:"a",track:0,position:30,playing:true),generation:generation))
        let returned=handoff.disconnect();XCTAssertEqual(returned,.init(bookID:"a",track:1,position:18,playing:false))
        XCTAssertFalse(handoff.receive(initial,generation:generation))
        let second=handoff.begin(.init(bookID:"b",track:0,position:3,playing:false))
        XCTAssertNotEqual(second,generation);XCTAssertFalse(handoff.receive(initial,generation:generation))
        XCTAssertFalse(handoff.receive(.init(bookID:"b",track:0,position:.nan,playing:true),generation:second))
        // The background lifecycle uses the same revoking paused handoff, without fabricating receiver progress.
        XCTAssertEqual(handoff.disconnect()?.playing,false)
    }
}
