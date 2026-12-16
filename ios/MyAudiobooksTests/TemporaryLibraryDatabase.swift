import Foundation

enum TemporaryLibraryDatabase {
    /// SwiftData can retain SQLite connections past XCTest teardown, even when the
    /// last container has left scope. Keep this test's unique database and sidecars
    /// outside the audio cleanup tree and let the temporary test host reclaim them.
    static func makeURL() -> URL {
        FileManager.default.temporaryDirectory.appending(path: "library-\(UUID().uuidString).store")
    }
}
