import SwiftUI

struct SeriesOverviewView: View {
    let seed: SourceBook
    let catalog: SourceCatalog
    @Bindable var library: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @State private var projection = SeriesOverviewProjection(works: [], nextID: nil)
    @State private var loading = false
    @State private var errors: [String] = []
    @State private var retry = 0
    @State private var reviewing = false
    @State private var readUndo: RatingUndo?
    @State private var selected: SourceBook?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.listenerOpenBook) private var openBook
    @Environment(AudibleAccountService.self) private var audible
    @Environment(LanguagePreferences.self) private var languages
    private var context: String { catalog.enabledIDs.sorted().joined() + audible.market.id + String(describing: languages.filter) + String(retry) + library.books.map { $0.id + String($0.finished) + $0.series.orEmpty }.joined() }
    var body: some View {
        List {
            Section {
                HStack(spacing: -12) {
                    ForEach(Array(projection.works.prefix(5).enumerated()), id: \.element.id) { index, work in
                        BookArtwork(title: work.preferred.title, coverURL: work.preferred.coverURL).frame(width: 56, height: 76)
                            .rotationEffect(.degrees(reduceMotion ? 0 : Double(index - min(2, projection.works.count / 2)) * 4))
                    }
                }.frame(maxWidth: .infinity).padding(.vertical, 12).accessibilityHidden(true)
                Text(seed.series ?? "Series").font(.title2.weight(.semibold))
                if !seed.author.isEmpty { Text(seed.author).foregroundStyle(.secondary) }
                Button(library.follows.contains(where: { $0.kind == "series" && $0.name == seed.series }) ? "Unfollow Series" : "Follow Series") {
                    do { if library.follows.contains(where: { $0.kind == "series" && $0.name == seed.series }) { try library.unfollow(kind: "series", name: seed.series ?? "") } else { try library.follow(kind: "series", name: seed.series ?? "") } } catch { library.errorMessage = error.localizedDescription }
                }
            }
            if loading { ProgressView("Checking Series Catalogs…") }
            if !errors.isEmpty { Section { Text("Some catalogs couldn’t be checked. Saved books remain available.").foregroundStyle(.secondary); Button("Try Again") { retry += 1 } } }
            if let next = projection.works.first(where: { $0.id == projection.nextID }) {
                Section("Continue This Series") { workRow(next) }
            }
            Section("Main Sequence") { ForEach(projection.works.filter { !$0.extra }) { workRow($0) } }
            if projection.works.contains(where: \.extra) { Section("Extras and Unnumbered Books") { ForEach(projection.works.filter(\.extra)) { workRow($0) } } }
            if !loading && projection.works.isEmpty { ContentUnavailableView("No Series Books Found", systemImage: "books.vertical", description: Text("Try another catalog or return to your saved books.")) }
            if let readUndo { Button("Undo Mark Books Read") { do { try library.undoDiscoveryMutation(readUndo); self.readUndo = nil } catch { library.errorMessage = error.localizedDescription } } }
            Button("Mark Books Read…") { reviewing = true }.disabled(projection.works.isEmpty)
        }.navigationTitle("Series").navigationBarTitleDisplayMode(.inline)
        .task(id: context) { await load() }
        .sheet(isPresented: $reviewing) { SeriesReadSelectionSheet(seed: seed, known: projection.works.flatMap(\.editions), store: library, catalog: catalog, onUndoAvailable: { readUndo = $0 }) }
        .navigationDestination(item: $selected) { book in SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: library) }
    }
    @ViewBuilder private func workRow(_ work: SeriesOverviewWork) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Button {
                if let id = work.localID, let book = library.books.first(where: { $0.id == id }) { openBook(book) }
                else { selected = work.preferred }
            } label: {
                HStack { BookArtwork(title: work.preferred.title, coverURL: work.preferred.coverURL).frame(width: 48, height: 64); VStack(alignment: .leading) { Text(work.ambiguous ? "Conflicting titles at book " + (work.position.map { String(format: "%g", $0) } ?? "unknown position") : work.preferred.title).foregroundStyle(.primary); Text(work.finished ? "Finished Listening" : work.localID == nil ? "Find Audio" : "Play or Continue").font(.caption).foregroundStyle(.secondary) }; Spacer(); Image(systemName: "chevron.right") }.frame(minHeight: 64).contentShape(Rectangle())
            }.buttonStyle(.plain)
            if work.editions.count > 1 { DisclosureGroup(work.ambiguous ? "\(work.editions.count) Recordings · Review Titles" : "\(work.editions.count) Editions") {
                ForEach(work.editions) { edition in
                    Button { selected = edition } label: { VStack(alignment: .leading) { Text(edition.title); Text([edition.language, edition.narrator, edition.releaseDate].compactMap { $0 }.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary) }.frame(minHeight: 44).contentShape(Rectangle()) }
                }
            } }
        }
    }
    private func load() async {
        let saved = library.books.map { (book: $0.sourceSeed, id: $0.id, finished: $0.finished, audio: library.hasAudio($0)) }
        let seed = self.seed
        let initial = await Task.detached { SeriesOverviewProjection.make(seed: seed, candidates: [], saved: saved) }.value
        guard !Task.isCancelled else { return }; projection = initial
        loading = true; errors = []
        var books: [SourceBook] = []
        for package in catalog.enabledPackages {
            do { books += try await catalog.searchBooks(seed.series ?? seed.title, sourceID: package.id) }
            catch is CancellationError { return }
            catch { errors.append(package.name) }
            guard !Task.isCancelled else { return }
        }
        let filter = languages.filter
        let candidates = books
        let result = await Task.detached { SeriesOverviewProjection.make(seed: seed, candidates: candidates.filter(filter.accepts), saved: saved) }.value
        guard !Task.isCancelled else { return }; projection = result; loading = false
    }
}
private extension Optional where Wrapped == String { var orEmpty: String { self ?? "" } }
