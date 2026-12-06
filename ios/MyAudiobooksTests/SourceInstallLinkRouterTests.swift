import XCTest
@testable import MyAudiobooks

final class SourceInstallLinkRouterTests: XCTestCase {
    func testEncodedPublicHTTPSPackageAndCatalogAreOnlyRoutedForReview() throws {
        for value in ["https://sources.example.org/books.source.json", "https://github.com/owner/repo"] {
            var link = URLComponents(); link.scheme = "myaudiobooks"; link.host = "install"
            link.queryItems = [URLQueryItem(name: "url", value: value)]
            XCTAssertEqual(try SourceInstallLinkRouter.parse(XCTUnwrap(link.url)).url.absoluteString, value)
        }
    }
    func testAmbiguousUnsafeAndUnrelatedLinksReject() throws {
        for raw in ["myaudiobooks://install", "myaudiobooks://elsewhere?url=https://example.org/x",
                    "myaudiobooks://install?url=http://example.org/x", "myaudiobooks://install?url=file:///private/tmp/x",
                    "myaudiobooks://install?url=https://127.0.0.1/x", "myaudiobooks://install?url=https://example.org/x&url=https://other.org/x",
                    "myaudiobooks://install?url=https://example.org/x&install=true", "myaudiobooks://install/extra?url=https://example.org/x",
                    "myaudiobooks://install?url=https://user:password@example.org/x"] {
            XCTAssertThrowsError(try SourceInstallLinkRouter.parse(XCTUnwrap(URL(string: raw))), raw)
        }
    }
}
