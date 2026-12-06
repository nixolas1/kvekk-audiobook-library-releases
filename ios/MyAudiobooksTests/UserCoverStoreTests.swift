import XCTest
import UIKit
@testable import MyAudiobooks

final class UserCoverStoreTests: XCTestCase {
    @MainActor func testReplacementSurvivesReloadWithoutChangingSourceMetadata() async throws {
        let root=FileManager.default.temporaryDirectory.appending(path:UUID().uuidString)
        defer { try? FileManager.default.removeItem(at:root) }
        let covers=UserCoverStore(root:root)
        let data=try XCTUnwrap(UIGraphicsImageRenderer(size:CGSize(width:24,height:40)).image { context in UIColor.orange.setFill(); context.fill(CGRect(x:0,y:0,width:24,height:40)) }.pngData())
        try await covers.replace(data:data,bookID:"book",stillExists:{true})
        let old=try XCTUnwrap(covers.coverURL(bookID:"book"))
        try await covers.replace(data:data,bookID:"book",stillExists:{true})
        let current=try XCTUnwrap(covers.coverURL(bookID:"book"))
        XCTAssertNotEqual(current,old)
        let reloaded=UserCoverStore(root:root)
        XCTAssertEqual(reloaded.coverURL(bookID:"book"),current)
        XCTAssertFalse(FileManager.default.fileExists(atPath:old.path)); XCTAssertTrue(FileManager.default.fileExists(atPath:current.path))
        try reloaded.remove(bookID:"book"); XCTAssertNil(reloaded.coverURL(bookID:"book"))
    }
    @MainActor func testDeletedBookAndInvalidImageNeverAttach() async throws {
        let root=FileManager.default.temporaryDirectory.appending(path:UUID().uuidString)
        defer { try? FileManager.default.removeItem(at:root) }
        let covers=UserCoverStore(root:root)
        do { try await covers.replace(data:Data([1,2,3]),bookID:"gone",stillExists:{true}); XCTFail("Invalid image attached") } catch {}
        let data=try XCTUnwrap(UIGraphicsImageRenderer(size:CGSize(width:10,height:10)).image { _ in }.pngData())
        do { try await covers.replace(data:data,bookID:"gone",stillExists:{false}); XCTFail("Deleted book attached") } catch {}
        XCTAssertNil(covers.coverURL(bookID:"gone"))
    }
    @MainActor func testCorruptIndexPreservesImagesAndBlocksDestructiveRewrite() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let directory = root.appending(path: "UserCovers")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let image = directory.appending(path: "user-cover-preserved.jpg")
        try Data([1, 2, 3]).write(to: image)
        try Data("broken".utf8).write(to: directory.appending(path: "index.json"))
        let covers = UserCoverStore(root: root)
        XCTAssertNotNil(covers.recoveryError)
        XCTAssertTrue(FileManager.default.fileExists(atPath: image.path))
        XCTAssertThrowsError(try covers.remove(bookID: "book"))
        XCTAssertEqual(try Data(contentsOf: directory.appending(path: "index.json")), Data("broken".utf8))
    }

}
