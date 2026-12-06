import Foundation
import Observation

@MainActor @Observable final class PublicShelfImportService {
    let spec: PublicLibrarySpec
    var profileInput: String
    var shelf: String
    private(set) var entries: [PublicShelfEntry] = []
    private(set) var selected: Set<String> = []
    private(set) var isLoading = false
    private(set) var status: String?
    private(set) var incomplete = false
    @ObservationIgnored private let client: PublicShelfClient
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private var task: Task<Void, Never>?
    init(spec: PublicLibrarySpec, defaults: UserDefaults = .standard, client: PublicShelfClient = PublicShelfClient()) {
        self.spec = spec; self.defaults = defaults; self.client = client
        profileInput = defaults.string(forKey: "public-library.profile." + spec.sourceID) ?? ""
        shelf = spec.shelves.first(where: { $0 == "to-read" }) ?? spec.shelves[0]
    }
    func changeProfile(_ input: String) {
        guard input != profileInput else { return }
        profileInput = input; reset()
    }
    func changeShelf(_ shelf: String) {
        guard shelf != self.shelf else { return }
        self.shelf = shelf; reset()
    }
    func reset() { cancel(); entries = []; selected = []; status = nil; incomplete = false }
    func cancel() {
        let wasLoading = isLoading
        generation = UUID(); task?.cancel(); task = nil; isLoading = false
        if wasLoading { status = "Loading cancelled." }
    }
    func toggle(_ id: String) {
        guard entries.contains(where: { $0.id == id }), !isLoading else { return }
        if selected.contains(id) { selected.remove(id) } else { selected.insert(id) }
    }
    func toggleAll() { selected = selected.count == entries.count ? [] : Set(entries.map(\.id)) }
    var selectedEntries: [PublicShelfEntry] { entries.filter { selected.contains($0.id) } }
    func load() {
        reset()
        guard let profileID = PublicLibrarySpec.profileID(profileInput) else { status = "Enter a Goodreads profile URL or numeric user ID."; return }
        guard spec.shelves.contains(shelf) else { status = "Choose one of this source’s shelves."; return }
        let token = generation, requestedShelf = shelf, spec = spec, client = client
        isLoading = true; status = "Loading shelf…"
        task = Task { [weak self] in
            do {
                let result = try await client.load(spec: spec, profileID: profileID, shelf: requestedShelf) { [weak self] count in
                    await self?.pageLoaded(count, token: token)
                }
                guard let self, generation == token, !Task.isCancelled else { return }
                entries = result.entries; selected = Set(result.entries.map(\.id)); incomplete = !result.complete
                defaults.set(profileID, forKey: "public-library.profile." + spec.sourceID)
                if !result.complete { status = "Shelf incomplete: \(entries.count) books loaded. " + (result.warning ?? "") }
                else if entries.isEmpty { status = "No books returned. Check the profile ID and that this shelf is public." }
                else { status = "\(entries.count) books loaded. Choose the books to import." }
                isLoading = false; task = nil
            } catch {
                guard let self, generation == token else { return }
                isLoading = false; task = nil
                if !(error is CancellationError) { status = "The public shelf could not be loaded. Try again later." }
            }
        }
    }
    private func pageLoaded(_ count: Int, token: UUID) { if generation == token { status = "Loaded \(count) books…" } }
    func imported(added: Int, alreadyPresent: Int) {
        selected = []
        status = "Added \(added) \(added == 1 ? "book" : "books"). \(alreadyPresent) already in your library were kept unchanged."
        if incomplete { status! += " Only the loaded portion of this incomplete shelf was imported." }
    }
    func importFailed() { status = "The shelf could not be imported. Your existing library was preserved." }
}
