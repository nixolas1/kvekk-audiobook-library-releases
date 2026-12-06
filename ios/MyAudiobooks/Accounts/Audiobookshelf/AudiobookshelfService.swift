import Foundation
import Observation
import ImageIO
import CryptoKit

@MainActor @Observable final class AudiobookshelfService {
    private(set) var connection: AudiobookshelfConnection?
    private(set) var libraries: [AudiobookshelfLibrary] = []
    private(set) var books: [AudiobookshelfItem] = []
    private(set) var total = 0
    private(set) var page = 0
    private(set) var query = ""
    private(set) var busy = false
    private(set) var error: String?
    private(set) var generation = UUID()
    private(set) var mappings: [AudiobookshelfMapping] = []
    let root: URL
    private let secrets: any AccountSecretStore
    private var ledgerAvailable = true
    private let library: LibraryStore
    private let transport: any AudiobookshelfTransport
    @ObservationIgnored private(set) var client: AudiobookshelfClient?
    @ObservationIgnored private var requestGeneration = UUID()
    private struct State: Codable { var connection: AudiobookshelfConnection?; var mappings: [AudiobookshelfMapping] }
    init(library: LibraryStore, secrets: any AccountSecretStore, root: URL, transport: any AudiobookshelfTransport = NativeAudiobookshelfTransport()) {
        self.library = library; self.secrets = secrets; self.root = root; self.transport = transport
        do {
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            if let data = try? Data(contentsOf: root.appending(path: "state.json")) {
                guard data.count <= 4 * 1024 * 1024 else { throw AudiobookshelfError.invalidResponse }
                let state = try JSONDecoder().decode(State.self, from: data); connection = state.connection; mappings = state.mappings
                if let connection, let data = try secrets.read(account: "abs." + connection.id.uuidString) {
                    let credentials = try JSONDecoder().decode(AudiobookshelfCredentials.self, from: data)
                    guard credentials.userID == connection.userID else { throw AudiobookshelfError.staleAccount }
                    client = try makeClient(connection, credentials: credentials)
                }
            }
        } catch { ledgerAvailable = false; self.error = "The saved server connection could not be opened. Existing records and local audio were kept." }
    }
    private func makeClient(_ connection: AudiobookshelfConnection, credentials: AudiobookshelfCredentials) throws -> AudiobookshelfClient {
        let key = "abs." + connection.id.uuidString, secrets = self.secrets, token = generation
        return AudiobookshelfClient(policy: try AudiobookshelfURLPolicy(connection.endpoint.absoluteString), credentials: credentials, transport: transport) { [weak self] next in
            try await MainActor.run {
                guard let self, self.generation == token, self.connection?.id == connection.id,
                      self.connection?.userID == connection.userID, next.userID == connection.userID else { throw AudiobookshelfError.staleAccount }
                try secrets.write(try JSONEncoder().encode(next), account: key)
            }
        }
    }
    func connect(endpoint: String, username: String, password: String, apiKey: String) async {
        guard ledgerAvailable else { return }
        let token = UUID(); requestGeneration = token; busy = true; error = nil
        defer { if requestGeneration == token { busy = false } }
        do {
            let policy = try AudiobookshelfURLPolicy(endpoint)
            let credentials: AudiobookshelfCredentials, user: AudiobookshelfUser
            if !apiKey.isEmpty {
                guard !apiKey.contains("\n"), !apiKey.contains("\r") else { throw AudiobookshelfError.invalidResponse }
                let provisional = AudiobookshelfCredentials(accessToken: apiKey, refreshToken: nil, userID: "", apiKey: true)
                let candidate = AudiobookshelfClient(policy: policy, credentials: provisional, transport: transport)
                user = try await candidate.me(); credentials = AudiobookshelfCredentials(accessToken: apiKey, refreshToken: nil, userID: user.id, apiKey: true)
            } else {
                (credentials, user) = try await AudiobookshelfClient(policy: policy, transport: transport).login(username: username, password: password)
            }
            try Task.checkCancellation(); guard requestGeneration == token else { return }
            let id = connection.flatMap { $0.endpoint == policy.endpoint && $0.userID == user.id ? $0.id : nil } ?? UUID()
            let value = AudiobookshelfConnection(id: id, endpoint: policy.endpoint, userID: user.id, username: user.username,
                libraryID: connection?.id == id ? connection?.libraryID : nil, canDownload: user.canDownload, canUpload: user.canUpload)
            try secrets.write(try JSONEncoder().encode(credentials), account: "abs." + id.uuidString)
            generation = UUID(); connection = value; client = try makeClient(value, credentials: credentials); books = []; libraries = []
            try persist(); await refreshLibraries()
        } catch is CancellationError { }
        catch { if requestGeneration == token { self.error = safe(error) } }
    }
    func disconnect() throws {
        if let connection { try secrets.remove(account: "abs." + connection.id.uuidString) }
        generation = UUID(); requestGeneration = UUID(); connection = nil; client = nil; books = []; libraries = []; busy = false; try persist()
    }
    func cancelLookup() { requestGeneration = UUID(); busy = false }
    func refreshLibraries() async {
        guard let client else { return }
        let account = generation, token = UUID(); requestGeneration = token; busy = true; error = nil
        defer { if requestGeneration == token { busy = false } }
        do {
            let found = try await client.libraries(); try Task.checkCancellation()
            guard account == generation, token == requestGeneration else { return }; libraries = found
            if let id = connection?.libraryID, !found.contains(where: { $0.id == id }) { connection?.libraryID = nil; books = [] }
            try persist()
        } catch is CancellationError { }
        catch { if account == generation, token == requestGeneration { self.error = safe(error) } }
    }
    func selectLibrary(_ id: String) throws { guard libraries.contains(where: { $0.id == id }) else { throw AudiobookshelfError.permission }; cancelLookup(); connection?.libraryID = id; books = []; page = 0; total = 0; try persist() }
    func browse(query: String, next: Bool = false) async {
        guard let client, let id = connection?.libraryID else { return }
        let account = generation, token = UUID(), target = next ? page + 1 : 0
        requestGeneration = token; busy = true; error = nil
        defer { if requestGeneration == token { busy = false } }
        do {
            let found = try await client.browse(library: id, page: target, query: query); try Task.checkCancellation()
            guard account == generation, token == requestGeneration, connection?.libraryID == id else { return }
            if !next { books = [] }; var seen = Set(books.map(\.id)); books += found.books.filter { seen.insert($0.id).inserted }
            self.query = query; page = target; total = found.total
        } catch is CancellationError { }
        catch { if account == generation, token == requestGeneration { self.error = safe(error) } }
    }
    func importItem(_ item: AudiobookshelfItem) throws -> LibraryBook {
        guard let connection, connection.libraryID == item.libraryID else { throw AudiobookshelfError.staleAccount }
        if let mapping = mapping(itemID: item.id), let book = library.books.first(where: { $0.id == mapping.bookID }) { return book }
        let identity = [connection.id.uuidString, connection.userID, item.libraryID, item.id].joined(separator: ":")
        let book = try library.saveCatalogBook(sourceID: "audiobookshelf", sourceBookID: identity, title: item.title, author: item.author,
            summary: item.summary, coverURL: nil, series: item.series, narrator: item.narrator, releaseDate: nil, durationSeconds: item.duration, sizeBytes: item.bytes)
        mappings.append(AudiobookshelfMapping(id: UUID(), connectionID: connection.id, userID: connection.userID, libraryID: item.libraryID,
            itemID: item.id, bookID: book.id, revision: item.mediaRevision, tracks: item.tracks)); try persist(); return book
    }
    func adoptExpandedMedia(_ item: AudiobookshelfItem, bookID: String) throws {
        guard let connection, connection.libraryID == item.libraryID,
              let i = mappings.firstIndex(where: { $0.connectionID == connection.id && $0.userID == connection.userID && $0.libraryID == item.libraryID && $0.itemID == item.id && $0.bookID == bookID }),
              let book = library.books.first(where: { $0.id == bookID }), !item.tracks.isEmpty else { throw AudiobookshelfError.staleAccount }
        // An already interpreted recording cannot inherit new offsets silently.
        if mappings[i].revision != item.mediaRevision && !mappings[i].tracks.isEmpty {
            throw AudiobookshelfError.staleAccount
        }
        if library.hasAudio(book), mappings[i].revision != item.mediaRevision { throw AudiobookshelfError.staleAccount }
        if book.tracks.isEmpty {
            book.tracks = item.tracks.map { AudioTrack(filename: "", title: $0.title, duration: $0.duration) }
            do { try library.context.save() } catch { library.context.rollback(); throw error }
        }
        mappings[i].revision = item.mediaRevision; mappings[i].tracks = item.tracks; try persist()
    }
    func mapping(itemID: String) -> AudiobookshelfMapping? {
        guard let connection else { return nil }; return mappings.first { $0.connectionID == connection.id && $0.userID == connection.userID && $0.libraryID == connection.libraryID && $0.itemID == itemID }
    }
    func cacheCover(itemID: String) async throws -> URL {
        guard let client, let connection else { throw AudiobookshelfError.notConnected }
        let token = generation; var url = URLComponents(url: try client.policy.url("api", "items", itemID, "cover"), resolvingAgainstBaseURL: false)!
        url.queryItems = [URLQueryItem(name: "width", value: "600"), URLQueryItem(name: "format", value: "jpeg")]
        let data = try await client.raw(url.url!, limit: 2 * 1024 * 1024); try Task.checkCancellation()
        guard token == generation, let source = CGImageSourceCreateWithData(data as CFData, nil), CGImageSourceGetCount(source) == 1,
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any], let width = props[kCGImagePropertyPixelWidth] as? Int,
              let height = props[kCGImagePropertyPixelHeight] as? Int, width > 0, height > 0, width <= 4096, height <= 4096, width * height <= 16_000_000 else { throw AudiobookshelfError.invalidResponse }
        let directory = root.appending(path: "Covers/" + connection.id.uuidString); try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let name = SHA256.hash(data: Data(itemID.utf8)).map { String(format: "%02x", $0) }.joined()
        let file = directory.appending(path: String(name.prefix(180)) + ".image"); try data.write(to: file, options: .atomic); return file
    }
    func acceptBaseline(mappingID: UUID, progress: AudiobookshelfRemoteProgress?) throws {
        guard let i = mappings.firstIndex(where: { $0.id == mappingID }), let connection,
              mappings[i].connectionID == connection.id, mappings[i].userID == connection.userID else { throw AudiobookshelfError.staleAccount }
        mappings[i].baseline = progress; try persist()
    }
    func applyServerProgress(bookID: String, progress: AudiobookshelfRemoteProgress) throws {
        guard let mapping = mappings.first(where: { $0.bookID == bookID }), let book = library.books.first(where: { $0.id == bookID }),
              let track = mapping.tracks.lastIndex(where: { $0.offset <= progress.position }) else { throw AudiobookshelfError.invalidResponse }
        library.checkpoint(bookID: bookID, trackIndex: track, position: min(mapping.tracks[track].duration, max(0, progress.position - mapping.tracks[track].offset)))
        library.setFinished(book, progress.finished)
    }
    func persist() throws { guard ledgerAvailable else { throw AudiobookshelfError.invalidResponse }; try JSONEncoder().encode(State(connection: connection, mappings: mappings)).write(to: root.appending(path: "state.json"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
    func safe(_ error: Error) -> String { (error as? AudiobookshelfError)?.localizedDescription ?? "The server could not complete the request. Local books and audio were kept." }
}
