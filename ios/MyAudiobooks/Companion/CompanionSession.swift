import Foundation
import Observation

/// An operation is owned by the book, not by a SwiftUI presentation. Reopening the
/// same book joins the existing transfer. Completed sessions release their memory map
/// when the last reader closes, leaving the private disk cache for the next launch.
@MainActor @Observable
final class CompanionSession {
    private static var running: [URL: CompanionSession] = [:]
    private let key: URL
    private let repository: CompanionRepository
    let work: CompanionWork
    private(set) var volume: CompanionVolume?
    private(set) var progress: CompanionProgress?
    private(set) var busy = false
    private(set) var pending: (CompanionPending, Int)?
    var error: CompanionError?
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var operation: UUID?

    private enum Request {
        case restore
        case local(URL)
        case acquire(CompanionCandidate?, resume: Bool)
        #if DEBUG
        case sample
        #endif
    }

    static func open(book: LibraryBook, store: LibraryStore) -> CompanionSession {
        let cache = CompanionCache(root: store.audioRoot.deletingLastPathComponent(), bookID: book.id)
        if let existing = running[cache.directory] { return existing }
        let work = CompanionWork(title: book.title, author: book.author, series: book.catalogSeries)
        let session = CompanionSession(cache: cache, work: work)
        session.start(.restore)
        return session
    }

    private init(cache: CompanionCache, work: CompanionWork) {
        key = cache.directory
        self.work = work
        repository = CompanionRepository(cache: cache)
    }

    func choose(_ url: URL) { start(.local(url)) }

    #if DEBUG
    func openSample() {
        guard CompanionSample.available else { return }
        start(.sample)
    }
    #endif

    func search(edition: CompanionCandidate? = nil, resume: Bool = false) {
        guard !CompanionAccess.localOnly else { return }
        start(.acquire(edition, resume: resume))
    }

    func cancel() { task?.cancel() }

    private func start(_ request: Request) {
        guard !busy, Self.running[key] == nil else { return }
        busy = true
        error = nil
        progress = nil
        let token = UUID()
        operation = token
        Self.running[key] = self
        task = Task {
            defer {
                operation = nil
                progress = nil
                busy = false
                task = nil
                Self.running.removeValue(forKey: key)
            }
            do {
                switch request {
                case .restore:
                    volume = try await repository.restore()
                case .local(let url):
                    progress = .analyzing
                    volume = try await repository.importBook(url)
                #if DEBUG
                case .sample:
                    progress = .analyzing
                    let url = try CompanionSample.make()
                    defer { try? FileManager.default.removeItem(at: url) }
                    volume = try await repository.importBook(url)
                #endif
                case .acquire(let candidate, let resume):
                    let alternatives = volume?.edition.alternatives ?? []
                    let cacheKey = key
                    volume = try await repository.acquire(work, selecting: candidate, alternatives: alternatives, resume: resume) { event in
                        Task { @MainActor in
                            guard let session = Self.running[cacheKey], session.operation == token else { return }
                            session.progress = event
                        }
                    }
                }
            } catch {
                if !Task.isCancelled {
                    if case .restore = request { self.error = .unavailable }
                    else { self.error = (error as? CompanionError) ?? .invalidBook }
                }
            }
            if !CompanionAccess.localOnly { pending = await repository.resumeState(for: work) }
        }
    }
}
