import XCTest
@testable import MyAudiobooks

final class LibrarySuggestionModelSmokeTests: XCTestCase {
    func testUnavailableModelsNeverInvokeGeneration() async throws {
        for availability in [LibrarySuggestionModel.Status.disabled, .preparing, .unsupportedLanguage, .unavailable] {
            let result = try await LibrarySuggestionModel.generateIfReady(availability) {
                XCTFail("Unavailable models must not create a generation session.")
                return "Unexpected output"
            }
            XCTAssertNil(result)
        }
    }

    @MainActor func testOnDeviceSummaryOfSyntheticDescription() async throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["KVEKK_TEST_FOUNDATION_MODELS"] == "1",
                          "Opt in to the on-device generation smoke test.")
        try XCTSkipUnless(LibrarySuggestionModel.status == .ready, "Apple Intelligence is unavailable for this device or language.")
        let book = LibraryBook(title: "Fixture title", author: "Fixture author")
        book.summary = """
            A librarian sets out to restore an old community garden. Neighbors bring seeds, tools and stories about \
            the flowers that once grew there. Over one summer, they learn to care for the garden together.
            """
        let synthetic = LibrarySuggestionBook(book, for: .summary)
        let result = try await LibrarySuggestionModel.summary(of: synthetic) { prompt in
            XCTAssertTrue(prompt.contains("old community garden"))
            XCTAssertFalse(prompt.contains("Fixture title"))
            XCTAssertFalse(prompt.contains("Fixture author"))
            let response: String?
            do { response = try await LibrarySuggestionModel.generate(prompt) }
            catch {
                let issue = error as NSError
                XCTFail("Foundation Models generation failed (\(issue.domain) \(issue.code)).")
                throw error
            }
            let text = try XCTUnwrap(response).trimmingCharacters(in: .whitespacesAndNewlines)
            XCTAssertFalse(text.isEmpty)
            return text
        }
        XCTAssertTrue(result.usedModel, "A publisher description fallback is not generated output.")
        XCTAssertFalse(result.detail.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        XCTAssertEqual(result.picks.map(\.id), [synthetic.id])
    }
}
