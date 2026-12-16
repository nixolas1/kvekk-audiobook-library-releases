import Foundation
import ImageIO
import UIKit
import UniformTypeIdentifiers
import XCTest
@testable import MyAudiobooks

final class CompanionArchiveTests: XCTestCase {
    func testDeflatedChapterAndBadCRC() throws {
        // Original 46-byte chapter, written with Python zipfile's raw DEFLATE method.
        let encoded = "UEsDBBQAAAAIAAAAkF3u2RBlKQAAAC4AAAALAAAAc3RvcnkueGh0bWyzySjJzbGzScpPqbSzKbDzy0zPKFEISCwuTkxPtdEvsLPRh0jpg9UBAFBLAQIUAxQAAAAIAAAAkF3u2RBlKQAAAC4AAAALAAAAAAAAAAAAAACAAQAAAABzdG9yeS54aHRtbFBLBQYAAAAAAQABADkAAABSAAAAAAA="
        var data = try XCTUnwrap(Data(base64Encoded: encoded))
        let archive = try CompanionArchive(data: data)
        XCTAssertEqual(String(decoding: try archive.read("story.xhtml"), as: UTF8.self), "<html><body><p>Night Passage</p></body></html>")
        XCTAssertThrowsError(try archive.read("story.xhtml", limit: 45))
        data[82 + 16] ^= 1
        XCTAssertThrowsError(try CompanionArchive(data: data).read("story.xhtml"))
        for n in [0, 2, 21, 45, 80, data.count - 1] {
            XCTAssertThrowsError(try CompanionArchive(data: Data(data.prefix(n))))
        }
    }

    func testPathsStayInsideTheArchiveEvenAfterPercentDecoding() {
        let base = "Book/Text/part.xhtml"
        XCTAssertEqual(CompanionPath.resolve("../Art/a+b%20c.jpg#map", from: base), "Book/Art/a+b c.jpg")
        XCTAssertEqual(CompanionPath.resolve("../../other.xhtml", from: base), "other.xhtml")
        XCTAssertEqual(CompanionPath.resolve("#here", from: base), base)
        XCTAssertEqual(CompanionPath.fragment("#part%202+3"), "part 2+3")
        for path in ["../../../escape", "..%2F..%2F..%2Fescape", "%2fetc%2fhosts", "//external.test/cover.png",
                     #"C:\file"#, "file:///private/data", "https%3A%2F%2Fexample.org", "data:text/plain,x",
                     "javascript:alert(1)", "bad%00name", "%5C..%5Csibling", "%nothex"] {
            XCTAssertNil(CompanionPath.resolve(path, from: base), path)
        }
    }

    func testXMLRejectsExternalEntitiesAndExcessiveNesting() throws {
        let dtd = #"<!DOCTYPE package [<!ENTITY token SYSTEM "file:///private/example">]><package>&token;</package>"#
        XCTAssertThrowsError(try CompanionXML.parse(Data(dtd.utf8)))
        XCTAssertThrowsError(try CompanionXML.parse(Data((String(repeating: "<a>", count: 80) + String(repeating: "</a>", count: 80)).utf8)))
        XCTAssertThrowsError(try CompanionXML.parse(Data("<package><manifest></package>".utf8)))
        let harmless = #"<?xml version="1.0"?><!DOCTYPE ncx SYSTEM "https://example.invalid/not-fetched"><ncx/>"#
        XCTAssertEqual(try CompanionXML.parse(Data(harmless.utf8)).name, "ncx")
    }

    func testChapterNumbersAndNames() {
        XCTAssertEqual(CompanionMatcher.score("Chapter II. The Nâmes", "2. The Names"), 1)
        XCTAssertEqual(CompanionMatcher.score("Chapter two", "II"), 1)
        XCTAssertEqual(CompanionMatcher.score("Chapter 10. Departure", "Chapter 1. Departure"), 0)
        XCTAssertGreaterThan(CompanionMatcher.score("The crossing", "Chapter II. The crossing"), 0.45)
        XCTAssertEqual(CompanionMatcher.score("", ""), 0)
    }
}

#if DEBUG
@MainActor final class CompanionParserTests: XCTestCase {
    private func generated(ncx: Bool = false, art: Bool = true) -> [(String, Data)] {
        CompanionSample.entries(art: art ? CompanionSample.chart() : nil, ncx: ncx)
    }

    private func analyze(_ files: [(String, Data)]) throws -> CompanionIndex {
        try CompanionAnalyzer.analyze(CompanionArchive(data: CompanionSample.archive(files)))
    }

    private func replace(_ files: [(String, Data)], _ name: String, _ transform: (String) -> String) -> [(String, Data)] {
        files.map { path, data in
            guard path == name else { return (path, data) }
            return (path, Data(transform(String(decoding: data, as: UTF8.self)).utf8))
        }
    }

    func testNavAndNCXPreserveSpineSharedFragmentsAndSections() throws {
        for ncx in [false, true] {
            let book = try analyze(generated(ncx: ncx))
            XCTAssertEqual(book.title, "Night Passage")
            XCTAssertEqual(book.author, "Kvekk")
            XCTAssertEqual(book.documents.map(\.section), [.front, .body, .end])
            XCTAssertEqual(book.chapters.map(\.document), [0, 1, 1, 2])
            XCTAssertEqual(book.chapters.map(\.fragment), [nil, "one", "two", nil])
            XCTAssertEqual(book.chapters.map(\.title), ["Frontispiece", "Chapter I. Departure", "Chapter II. The crossing", "Afterword"])
            XCTAssertEqual(book.gallery.map(\.chapter), [0, 1, 2, 3])
            XCTAssertEqual(book.gallery.map(\.ordinal), [0, 0, 1, 0])
            XCTAssertEqual(book.gallery.map(\.width), [720, 720, 720, 720])
            XCTAssertEqual(book.gallery.map(\.height), [440, 440, 440, 440])
            XCTAssertEqual(book.images[2].caption, "The same stars at midnight")
            XCTAssertEqual(book.nearby(2).first?.id, 2)
            XCTAssertEqual(Set(book.images.map(\.path)).count, 1)
            XCTAssertTrue(book.hasInteriorArt)
        }
    }

    func testExactOccurrenceNavigationAndFollowing() throws {
        let book = try analyze(generated())
        let matched = CompanionMatcher.match(.init(title: "Chapter 2: The Crossing", index: 1, count: 2), in: book)
        XCTAssertEqual(matched, CompanionChapterMatch(chapter: 2, approximate: false))
        let approximate = CompanionMatcher.match(.init(title: "Track", index: 0, count: 2), in: book)
        XCTAssertEqual(approximate, CompanionChapterMatch(chapter: 1, approximate: true))
        var navigation = CompanionNavigation(chapter: 1)
        let initial = CompanionRenderContext.location(for: navigation, in: book)
        XCTAssertEqual(initial?.fragment, CompanionRenderContext.anchor("one"))
        let second = try XCTUnwrap(book.occurrence(document: 1, ordinal: 1))
        XCTAssertEqual(second.id, 2)
        navigation.setFollowing(false, listening: 2, in: book)
        navigation.audioChanged(2, in: book)
        XCTAssertEqual(navigation.chapter, 1)
        navigation.show(second, in: book)
        XCTAssertEqual(navigation.chapter, 2)
        XCTAssertEqual(CompanionRenderContext.location(for: navigation, in: book)?.fragment, "picture-1")
        navigation.go(1, in: book)
        XCTAssertNotEqual(CompanionRenderContext.location(for: navigation, in: book), initial)
        navigation.go(-1, in: book)
        XCTAssertEqual(navigation.chapter, 1)
        navigation.setFollowing(true, listening: 2, in: book)
        XCTAssertEqual(navigation.chapter, 2)
        XCTAssertNil(navigation.pictureOrdinal)
        XCTAssertEqual(CompanionRenderContext.location(for: navigation, in: book)?.fragment, CompanionRenderContext.anchor("two"))
    }

    func testTextOnlyAndCoverOnlyKeepTheReaderAvailable() throws {
        let text = try analyze(generated(art: false))
        XCTAssertTrue(text.gallery.isEmpty)
        XCTAssertFalse(text.hasInteriorArt)
        XCTAssertGreaterThan(text.documents[1].wordCount, 12)
        let cover = try analyze(replace(generated(), "Book/book.opf") {
            $0.replacingOccurrences(of: #"id="chart""#, with: #"id="chart" properties="cover-image""#)
        })
        XCTAssertFalse(cover.hasInteriorArt)
        XCTAssertEqual(cover.gallery.first?.kind, .cover)
    }

    func testEXIFRotationAndSmallDecorations() throws {
        let chart = CompanionSample.chart()
        let original = try XCTUnwrap(CompanionRaster.decode(chart, maximum: 720))
        let data = NSMutableData()
        let encoder = try XCTUnwrap(CGImageDestinationCreateWithData(data as CFMutableData, UTType.jpeg.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(encoder, original, [kCGImagePropertyOrientation: 6] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(encoder))
        let dimensions = try XCTUnwrap(CompanionRaster.dimensions(data as Data))
        XCTAssertEqual(dimensions, CompanionRaster.Size(width: 440, height: 720))
        let displayed = try XCTUnwrap(CompanionRaster.decode(data as Data, maximum: 720))
        XCTAssertEqual(displayed.width, 440)
        XCTAssertEqual(displayed.height, 720)
        let icon = try XCTUnwrap(CompanionRaster.decode(chart, maximum: 40))
        let small = try XCTUnwrap(UIImage(cgImage: icon).pngData())
        let book = try analyze(CompanionSample.entries(art: small, ncx: false))
        XCTAssertFalse(book.images.isEmpty)
        XCTAssertTrue(book.images.allSatisfy { $0.kind == .decoration })
        XCTAssertTrue(book.gallery.isEmpty)
    }

    func testSyntheticOriginServesOnlyChaptersAndReencodedRasterData() async throws {
        let archive = try CompanionArchive(data: CompanionSample.archive(generated()))
        let book = try CompanionAnalyzer.analyze(archive)
        let edition = CompanionEdition(version: 1, generation: UUID(), index: book, candidate: nil,
                                       alternatives: [], fileSize: 0)
        let resources = CompanionResources(volume: CompanionVolume(edition: edition, archive: archive))
        let page = try XCTUnwrap(CompanionRenderContext.location(for: .init(chapter: 3), in: book))
        let result = try await resources.response(for: page)
        XCTAssertEqual(result.mime, "text/html")
        XCTAssertTrue(String(decoding: result.data, as: UTF8.self).contains("The chart is folded away"))
        let asset = try XCTUnwrap(URL(string: "kvekk-epub://reader/asset/2"))
        let image = try await resources.response(for: asset)
        XCTAssertEqual(image.mime, "image/png")
        XCTAssertNotNil(CompanionRaster.dimensions(image.data))
        for address in ["kvekk-epub://reader/open/2", "file:///private/test", "https://example.invalid/banner.png"] {
            do {
                _ = try await resources.response(for: XCTUnwrap(URL(string: address)))
                XCTFail("Unexpected resource access")
            } catch { XCTAssertEqual(error as? CompanionError, .unsafe) }
        }
    }

    func testBlockedMarkupNeverReachesTheRenderedChapter() throws {
        let files = replace(generated(), "Book/story.xhtml") { source in
            let malicious = """
            <base href="https://external.invalid/"><meta http-equiv="refresh" content="0;url=https://external.invalid">
            <script src="https://external.invalid/code">steal()</script><style>@import url(https://external.invalid)</style>
            <iframe src="file:///private/data"></iframe><object data="https://external.invalid"></object>
            <a href="javascript:steal()">Preserved text</a><img src="https://external.invalid/track" onerror="steal()">
            <img src="file:///private/data"><p onclick="steal()" style="background:url(https://external.invalid)">Words</p>
            <a href="#two">Second chapter</a>
            """
            return source.replacingOccurrences(of: "</body>", with: malicious + "</body>")
        }
        let archive = try CompanionArchive(data: CompanionSample.archive(files))
        let book = try CompanionAnalyzer.analyze(archive)
        let context = CompanionRenderContext(index: book, document: 1)
        let html = String(decoding: try context.html(archive: archive), as: UTF8.self)
        for unsafe in ["<script", "steal()", "file:", "external.invalid", "javascript:", "onerror=", "onclick=", "<iframe", "<object", "<base "] {
            XCTAssertFalse(html.contains(unsafe), unsafe)
        }
        XCTAssertTrue(html.contains("Preserved text"))
        XCTAssertTrue(html.contains("default-src 'none'"))
        XCTAssertTrue(html.contains("connect-src 'none'"))
        XCTAssertTrue(html.contains("kvekk-epub://reader/open/2"))
        XCTAssertTrue(html.contains("id=\"picture-1\""))
        XCTAssertTrue(html.contains("kvekk-epub://reader/link/1#two"))
        for url in ["https://example.org", "file:///private/test", "kvekk-epub://other/asset/0",
                    "kvekk-epub://reader/asset/999", "kvekk-epub://reader/asset/%2e%2e",
                    "kvekk-epub://reader/page/-1", "kvekk-epub://user@reader/asset/0"] {
            XCTAssertNil(CompanionRenderContext.route(try XCTUnwrap(URL(string: url)), in: book), url)
        }
    }

    func testRejectsMissingEmptyDuplicatedAndOversizedSpineContent() throws {
        let files = generated(art: false)
        XCTAssertThrowsError(try analyze(files.filter { $0.0 != "Book/story.xhtml" }))
        XCTAssertThrowsError(try analyze(replace(files, "Book/story.xhtml") { _ in "<html><body></body></html>" }))
        XCTAssertThrowsError(try analyze(replace(files, "Book/book.opf") {
            $0.replacingOccurrences(of: "</spine>", with: "<itemref idref=\"story\"/></spine>")
        }))
        XCTAssertThrowsError(try analyze(replace(files, "Book/story.xhtml") { _ in
            String(repeating: "x", count: CompanionArchive.documentLimit + 1)
        }))
        XCTAssertThrowsError(try analyze(files + [("../escape", Data())]))
        XCTAssertThrowsError(try analyze(files + [("Book/STORY.xhtml", Data())]))
        XCTAssertThrowsError(try analyze(files + [("/absolute", Data())]))
    }
}
#endif
