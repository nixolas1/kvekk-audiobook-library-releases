import XCTest
import SwiftData
@testable import MyAudiobooks

@MainActor final class BookTransferPresentationTests: XCTestCase {
    func testOnlyExactCurrentSavedRecordCanExposeTransfer() {
        let current = LibraryBook(id: "same", title: "Book")
        let replaced = LibraryBook(id: "same", title: "Book")
        let stale = BookTransferPresentation.Entry(bookID: current.id, recordID: replaced.persistentModelID, createdAt: .now, route: .torrent("stale"), stage: "Downloading", progress: 0.8, ready: false)
        XCTAssertNil(BookTransferPresentation.select(bookID: current.id, recordID: current.persistentModelID, hasAudio: false, entries: [stale]))
    }
    func testFullProgressIsStillTransferUntilManagedAudioExists() {
        let book = LibraryBook(title: "Book")
        let entry = BookTransferPresentation.Entry(bookID: book.id, recordID: book.persistentModelID, createdAt: .now, route: .torrent("job"), stage: "Validating and Saving Audio", progress: 1, ready: false)
        let status = BookTransferPresentation.select(bookID: book.id, recordID: book.persistentModelID, hasAudio: false, entries: [entry])
        XCTAssertEqual(status?.route, .torrent("job"))
        XCTAssertEqual(status?.stage, "Validating and Saving Audio")
        XCTAssertFalse(status?.audioMissing ?? true)
        XCTAssertNil(BookTransferPresentation.select(bookID: book.id, recordID: book.persistentModelID, hasAudio: true, entries: [entry]), "Validated attached audio takes the existing Play branch")
    }
    func testByteCompletionDoesNotMasqueradeAsVerificationProgress() {
        XCTAssertEqual(BookTransferPresentation.nativeProgress(state: .downloading, byteProgress: 1), 1)
        XCTAssertNil(BookTransferPresentation.nativeProgress(state: .checking, byteProgress: 1))
        XCTAssertNil(BookTransferPresentation.nativeProgress(state: .saving, byteProgress: 1))
        XCTAssertNil(BookTransferPresentation.nativeProgress(state: .ready, byteProgress: 1))
    }
    func testReadyWithMissingFilesGetsRepairStatusInsteadOfPlay() {
        let book = LibraryBook(title: "Book")
        let entry = BookTransferPresentation.Entry(bookID: book.id, recordID: book.persistentModelID, createdAt: .now, route: .http, stage: "Ready to Play", progress: 1, ready: true)
        let status = BookTransferPresentation.select(bookID: book.id, recordID: book.persistentModelID, hasAudio: false, entries: [entry])
        XCTAssertEqual(status?.audioMissing, true)
        XCTAssertNil(status?.progress)
        XCTAssertEqual(status?.stage, "Downloaded audio is missing from this device.")
    }
}
