import AppIntents
import Foundation

enum LocalListeningError: LocalizedError, Equatable {
    case unavailable, noRecentBook, noMatch, ambiguous, sameTitleAndAuthor, casting

    var errorDescription: String? {
        switch self {
        case .unavailable: return "This download is unavailable. Open Kvekk to check your library."
        case .noRecentBook: return "There’s no unfinished download to continue."
        case .noMatch: return "No downloaded audiobook matched."
        case .ambiguous: return "Several downloads matched. Include the title and author or choose a recording in Kvekk."
        case .sameTitleAndAuthor: return "More than one recording has that title and author. Choose the recording in Kvekk."
        case .casting: return "Stop casting before playing a download on this iPhone."
        }
    }
}

enum LocalListeningSelection {
    case resume
    case named(String)

    func resolve(in catalog: CarPlayCatalog) throws -> CarPlayBook {
        switch self {
        case .resume:
            guard let row = catalog.featured.first, !row.finished,
                  (row.lastPlayedAt?.timeIntervalSince1970 ?? 0) > 0 else { throw LocalListeningError.noRecentBook }
            return row
        case .named(let query):
            let key = Self.normalized(query)
            let words = key.split(separator: " ").map(String.init)
            guard !words.isEmpty else { throw LocalListeningError.noMatch }
            let matches = catalog.downloaded.filter { book in
                let separator = !book.author.isEmpty && key.contains(" by ") ? " by " : " "
                let text = Self.normalized(book.title + separator + book.author + " " + book.series)
                return words.allSatisfy { text.contains($0) }
            }
            let exact = matches.filter { Self.normalized($0.title) == key }
            let ranked = exact.isEmpty ? matches : exact
            guard let row = ranked.first else { throw LocalListeningError.noMatch }
            if ranked.count > 1 {
                let choices = Set(ranked.map { Self.normalized($0.title + " " + $0.author) })
                throw choices.count == 1 ? LocalListeningError.sameTitleAndAuthor : LocalListeningError.ambiguous
            }
            return row
        }
    }

    private static func normalized(_ text: String) -> String {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive],
                     locale: Locale(identifier: "en_US_POSIX"))
            .components(separatedBy: CharacterSet.alphanumerics.inverted)
            .filter { !$0.isEmpty }.joined(separator: " ")
    }
}

/// No AppEntity, donation or indexed book names. Only a user-initiated request
/// can read the local, decoder-verified catalog shared with the car interface.
@MainActor struct LocalListeningRequest {
    let library: CarPlayLibrary
    private let request: UUID
    private let generation: UUID

    init(library: CarPlayLibrary) {
        self.library = library
        request = library.player.beginManualPlayRequest()
        generation = library.store.removalGeneration
    }

    static func run(_ selection: LocalListeningSelection) async throws {
        try Task.checkCancellation()
        guard let library = CarPlaySceneDelegate.library else { throw LocalListeningError.unavailable }
        guard !library.player.isCasting else { throw LocalListeningError.casting }
        let request = Self(library: library)
        let catalog = await library.catalog()
        try request.play(selection, in: catalog, current: CarPlaySceneDelegate.library)
    }

    func play(_ selection: LocalListeningSelection, in catalog: CarPlayCatalog, current: CarPlayLibrary?) throws {
        try Task.checkCancellation()
        let player = library.player
        guard library === current, generation == library.store.removalGeneration,
              request == player.manualIntentGeneration else { throw CancellationError() }
        guard !player.isCasting else { throw LocalListeningError.casting }
        let row = try selection.resolve(in: catalog)
        guard let book = row.resolve(in: library.store), let live = CarPlayBook(book, store: library.store),
              live.title == row.title, live.author == row.author, live.series == row.series,
              live.finished == row.finished, live.lastPlayedAt == row.lastPlayedAt else {
            throw LocalListeningError.unavailable
        }
        do { try library.prepare(row) }
        catch { throw LocalListeningError.unavailable }
        if !player.isPlaying {
            if row.finished { player.seek(trackIndex: 0, positionSeconds: 0) }
            player.play()
        }
        if player.errorMessage != nil { throw LocalListeningError.unavailable }
    }
}

struct ContinueListeningIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Continue Listening"
    static let description = IntentDescription("Resume the most recent unfinished audiobook downloaded on this device.")
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresAuthentication

    func perform() async throws -> some IntentResult {
        try await LocalListeningRequest.run(.resume)
        return .result()
    }
}

struct PlayDownloadedBookIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Play a Downloaded Book"
    static let description = IntentDescription("Play a local audiobook by title or author.")
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresAuthentication

    @Parameter(title: "Title or author", requestValueDialog: "Which downloaded book should I play?")
    var query: String

    func perform() async throws -> some IntentResult {
        do { try await LocalListeningRequest.run(.named(query)) }
        catch LocalListeningError.ambiguous {
            throw $query.needsValueError("Several downloads matched. What’s the book’s title and author?")
        } catch LocalListeningError.noMatch {
            throw $query.needsValueError("No download matched. What’s the title or author?")
        }
        return .result()
    }
}

struct KvekkListeningShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: ContinueListeningIntent(),
                    phrases: ["Continue listening in \(.applicationName)", "Resume my book in \(.applicationName)"],
                    shortTitle: "Continue Listening", systemImageName: "headphones")
        AppShortcut(intent: PlayDownloadedBookIntent(),
                    phrases: ["Play a book in \(.applicationName)"],
                    shortTitle: "Play a Book", systemImageName: "book.closed")
    }
}
