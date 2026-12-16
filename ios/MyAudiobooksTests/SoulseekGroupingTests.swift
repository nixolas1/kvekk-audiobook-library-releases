import Foundation
import XCTest
@testable import MyAudiobooks

final class SoulseekGroupingTests: XCTestCase {
    private func seed(_ title: String, author: String = "John Scalzi", series: String? = nil) -> SourceBook {
        SourceBook(sourceID: "audible", bookID: "synthetic", title: title, author: author,
                   summary: "", coverURL: nil, series: series, narrator: nil, releaseDate: nil,
                   durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
    private func peer(_ name: String = "reader", files: [SoulseekFile], available: Bool = true) -> SoulseekResponse {
        SoulseekResponse(username: name, files: files, hasSlot: available, speed: 125_000, queue: 5)
    }
    private func file(_ name: String, seconds: Int? = 1200) -> SoulseekFile {
        SoulseekFile(path: "@@books\\Audiobooks\\Frank Herbert\\Dune\\" + name, size: 50_000_000, bitrate: 128, seconds: seconds)
    }

    func testQueryUsesActualWorkAndNeverRepeatsSurname() {
        let target = seed("Old Man’s War, Book 1: Military Science Fiction Adventure", series: "Old Man's War #1")
        XCTAssertEqual(SoulseekQuery.variants(for: target), ["Old Mans War John Scalzi", "Old Mans War Scalzi", "Old Mans War"])
        let sequel = seed("Old Man's War, Book 2: The Ghost Brigades", series: "Old Man’s War #2")
        XCTAssertEqual(SoulseekQuery.variants(for: sequel).first, "The Ghost Brigades John Scalzi")
        let named = seed("Old Man's War: The Ghost Brigades", series: "Old Man’s War #2")
        XCTAssertEqual(SoulseekQuery.variants(for: named).first, "The Ghost Brigades John Scalzi")
        XCTAssertEqual(SoulseekQuery.variants(for: seed("Ender's Game: Author's Definitive Edition", author: "Orson Scott Card")).first,
                       "Enders Game Orson Scott Card")
        XCTAssertEqual(SoulseekQuery.variants(for: seed("Dune", author: "Unknown author")), ["Dune"])
        XCTAssertEqual(SoulseekQuery.variants(for: seed("The Book", author: "Cher")), ["The Book Cher", "The Book"])
        XCTAssertEqual(SoulseekQuery.fallback("Dune Frank Herbert"), "Dune Herbert")
        XCTAssertEqual(SoulseekQuery.fallback("The Way of Kings Brandon Sanderson"), "Way of Kings Sanderson")
        XCTAssertNil(SoulseekQuery.fallback("The Lord of the Rings"))
    }

    func testMultiDiscFoldersSortNumericallyAndKeepPeerSpecificFacts() throws {
        let first = peer(files: [file("CD 10\\01.mp3"), file("CD 2\\01.mp3"), file("CD 1\\10.mp3"),
                                 file("CD 1\\02.mp3"), file("CD 1\\02.mp3"), file("sample.mp3"), file("cover.jpg")])
        let alternate = SoulseekFile(path: "@@books\\Audiobooks\\Frank Herbert\\Dune\\Dune.m4b", size: 1_000_000_000, bitrate: 64)
        let second = peer("reader2", files: [alternate], available: false)
        let offers = SoulseekGrouping.offers(for: "Dune Frank Herbert", responses: [first, second])
        XCTAssertEqual(offers.count, 2)
        let offer = try XCTUnwrap(offers.first(where: { $0.username == "reader" }))
        XCTAssertEqual(offer.files.map(\.path), ["CD 1\\02.mp3", "CD 1\\10.mp3", "CD 2\\01.mp3", "CD 10\\01.mp3"].map { file($0).path })
        XCTAssertEqual(offer.title, "Dune")
        XCTAssertEqual(offer.author, "Frank Herbert")
        XCTAssertEqual(offer.bytes, 200_000_000)
        XCTAssertEqual(offer.seconds, 4800)
        XCTAssertEqual(offer.format, "MP3")
        XCTAssertEqual(offer.bitrateLabel, "128 kbps")
        XCTAssertEqual(offer.book.summary, "")
        XCTAssertNil(offer.book.coverURL)
        XCTAssertNil(offer.book.narrator)
        XCTAssertNil(offer.book.series)
        XCTAssertNil(offer.book.audioURL)
        let other = try XCTUnwrap(offers.first(where: { $0.username == "reader2" }))
        XCTAssertEqual(other.seconds, 0)
        XCTAssertEqual(other.bytes, 1_000_000_000)
        XCTAssertEqual(other.bitrateLabel, "64 kbps")
        XCTAssertEqual(other.format, "M4B")
        XCTAssertEqual(other.availability, "5 in queue")
        XCTAssertNotEqual(offer.id, other.id)
    }

    func testMixedFactsDuplicatesAndUnrelatedBooks() throws {
        let one = file("01.mp3")
        var two = file("02.mp3", seconds: nil)
        two.bitrate = 96
        let responses = [peer(files: [one, two])]
        let offer = try XCTUnwrap(SoulseekGrouping.offers(for: "Dune", responses: responses).first)
        XCTAssertEqual(offer.seconds, 0)
        XCTAssertEqual(offer.bitrateLabel, "96–128 kbps")
        XCTAssertEqual(offer.id, SoulseekGrouping.offers(for: "Dune", responses: [peer(files: [two, one])]).first?.id)
        let conflict = SoulseekFile(path: one.path, size: 88_000_000)
        XCTAssertTrue(SoulseekGrouping.offers(for: "Dune", responses: [peer(files: [one, conflict])]).isEmpty)
        XCTAssertTrue(SoulseekGrouping.offers(for: "Unrelated Fantasy", responses: responses).isEmpty)
        let others = peer(files: [file("Book 1\\chapter.mp3"), file("Book 2\\chapter.mp3")])
        XCTAssertEqual(SoulseekGrouping.offers(for: "Dune", responses: [others]).count, 2)
        let formats = peer(files: [file("MP3\\01.mp3"), file("MP3\\02.mp3"), file("FLAC\\01.flac")])
        let split = SoulseekGrouping.offers(for: "Dune", responses: [formats])
        XCTAssertEqual(split.count, 2)
        XCTAssertEqual(split.first(where: { $0.format == "MP3" })?.files.count, 2)
        let loose = peer(files: [SoulseekFile(path: "Dune.m4b", size: 321), SoulseekFile(path: "Dune Messiah.m4b", size: 654)])
        XCTAssertEqual(SoulseekGrouping.offers(for: "Dune", responses: [loose]).count, 2)
    }

    func testRejectsUnsafeNamesAndFalseAudio() {
        for path in ["", "/absolute.m4b", "../Dune.mp3", "Dune\\..\\track.mp3", "Dune/./track.mp3",
                     "Dune//track.mp3", "Dune/\u{202e}track.mp3", "Dune\\track\u{0}.mp3",
                     "Dune\\note.txt", "Dune\\file.mp3.exe", "Dune\\.mp3", String(repeating: "a", count: 256) + "/Dune.mp3"] {
            XCTAssertFalse(SoulseekFile(path: path, size: 1).valid, path)
        }
        for size: Int64 in [0, -1, Int64.max, SoulseekFile.maxBytes + 1] {
            XCTAssertFalse(SoulseekFile(path: "Dune.mp3", size: size).valid)
        }
        let invalid = Data("<html>fake audio</html>".utf8)
        for ext in SoulseekFile.extensions { XCTAssertFalse(SoulseekFiles.matchesAudio(invalid, ext: ext)) }
        let wave = Data("RIFF....WAVE".utf8)
        XCTAssertTrue(SoulseekFiles.matchesAudio(wave, ext: "wav"))
        XCTAssertFalse(SoulseekFiles.matchesAudio(wave, ext: "mp3"))
        XCTAssertTrue(SoulseekFiles.matchesAudio(Data("....ftypM4B ".utf8), ext: "m4b"))
        XCTAssertFalse(SoulseekFiles.matchesAudio(Data("OggS........".utf8), ext: "ogg"))
        XCTAssertFalse(SoulseekFiles.matchesAudio(Data("ID3...........".utf8), ext: "mp3"))
    }
}
