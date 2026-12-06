import Foundation
import Observation

/// App-owned serial intent queue; leaving a picker never cancels committed user intent.
@MainActor @Observable final class DiscoveryRatingActions {
    private let library: LibraryStore
    private let save: @MainActor (SourceBook, String?) throws -> RatingUndo
    @ObservationIgnored private var tail: Task<Void, Never>?
    struct Override { let verdict: String?; let request: UUID; var pending: Bool }
    private(set) var overrides: [String: Override] = [:]
    private var intentions: [String: String?] = [:]
    private(set) var undo: RatingUndo?
    private(set) var error: String?
    init(library: LibraryStore, save: (@MainActor (SourceBook, String?) throws -> RatingUndo)? = nil) {
        self.library = library; self.save = save ?? { try library.rateFinishedBook($0, verdict: $1) }
    }
    func rate(_ book: SourceBook, verdict: String) {
        let key = book.workKey
        let current: String? = intentions.keys.contains(key) ? intentions[key]! : library.feedback(for: book)
        let desired: String? = current == verdict ? nil : verdict
        intentions[key] = .some(desired)
        let request = UUID(); overrides[key] = Override(verdict: desired, request: request, pending: true)
        let previous = tail
        tail = Task { @MainActor [self] in
            await previous?.value
            do {
                undo = try save(book, desired); error = nil
                if overrides[key]?.request == request { overrides[key] = Override(verdict: desired, request: request, pending: false) }
            } catch {
                self.error = error.localizedDescription
                if overrides[key]?.request == request { overrides[key] = nil; intentions.removeValue(forKey: key) }
            }
        }
    }
    func undoLast(source: SourceBook? = nil) {
        let previous = tail
        tail = Task { @MainActor [self] in
            await previous?.value
            guard let undo else { return }
            do { try library.undoDiscoveryMutation(undo); self.undo = nil; intentions.removeAll(); overrides.removeAll() }
            catch { self.error = error.localizedDescription }
        }
    }
    func clearError() { error = nil }
    func settled() async { await tail?.value }
}

/// Freeze the reached prefix; only the unseen suffix adopts new ranking. IDs are work keys.
struct DiscoveryRetainedPrefix: Sendable {
    private(set) var reached: [String] = []
    private(set) var anchor: String?
    mutating func reached(_ id: String) { if !reached.contains(id) { reached.append(id) }; anchor = id }
    func ordered(_ ranked: [String]) -> [String] {
        let frozen = Set(reached)
        var seen = Set<String>()
        return (reached + ranked.filter { !frozen.contains($0) }).filter { seen.insert($0).inserted }
    }
}
