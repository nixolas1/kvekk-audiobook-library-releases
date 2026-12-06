import SwiftUI
import SharedCore

/// A draft only: opening, changing selection and cancelling never touch the library.
struct SeriesReadSelection {
    private(set) var books: [SourceBook] = []
    private(set) var selected = Set<String>()
    private var seen = Set<String>()

    mutating func merge(_ candidates: [SourceBook], seed: SourceBook) {
        let identity = LibraryPresentation.seriesKey(seed)
        guard !identity.isEmpty else { return }
        for book in candidates where LibraryPresentation.seriesKey(book) == identity {
            if seen.insert(book.workKey).inserted { books.append(book); selected.insert(book.workKey) }
        }
        books.sort {
            let lhs = SearchRanking.shared.seriesPosition(series: $0.series)?.doubleValue ?? .greatestFiniteMagnitude
            let rhs = SearchRanking.shared.seriesPosition(series: $1.series)?.doubleValue ?? .greatestFiniteMagnitude
            if lhs != rhs { return lhs < rhs }
            if $0.title != $1.title { return $0.title.localizedStandardCompare($1.title) == .orderedAscending }
            return $0.id < $1.id
        }
    }
    mutating func toggle(_ key: String) { if !selected.insert(key).inserted { selected.remove(key) } }
    mutating func selectAll(_ value: Bool) { selected = value ? Set(books.map(\.workKey)) : [] }
    var selectedBooks: [SourceBook] { books.filter { selected.contains($0.workKey) } }
}

struct SeriesReadSelectionSheet: View {
    let seed: SourceBook
    @Bindable var store: LibraryStore
    @State private var session: SourceCatalog
    @State private var draft = SeriesReadSelection()
    @State private var saveError: String?
    private let onUndoAvailable: (RatingUndo) -> Void
    private let known: [SourceBook]
    private let onSaved: ([SourceBook]) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerPalette) private var palette

    init(seed: SourceBook, known: [SourceBook], store: LibraryStore, catalog: SourceCatalog, onSaved: @escaping ([SourceBook]) -> Void = { _ in }, onUndoAvailable: @escaping (RatingUndo) -> Void = { _ in }) {
        self.seed = seed; self.known = known; self.store = store; self.onSaved = onSaved; self.onUndoAvailable = onUndoAvailable
        _session = State(initialValue: catalog.makeSession())
    }
    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text(SearchRanking.shared.seriesName(series: seed.series)).font(ListenerTypography.serif(24))
                    Text("Selected books will be marked read. Unchecked books stay unchanged.").font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                }.listRowBackground(palette.surface)
                Section {
                    if session.isLoading { ProgressView("Finding books in this series…") }
                    Text("Known books from your library and enabled sources. Catalogs may omit books or editions.").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                    ForEach(session.errors.keys.sorted(), id: \.self) { key in
                        Text("\(key): \(session.errors[key] ?? "Could not load books")").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                    }
                    if !session.isLoading && !session.errors.isEmpty { Button("Retry lookup") { lookup() } }
                    HStack {
                        Button("Select all") { draft.selectAll(true) }
                            .buttonStyle(.borderless).frame(minHeight: 44)
                        Spacer()
                        Button("Select none") { draft.selectAll(false) }
                            .buttonStyle(.borderless).frame(minHeight: 44)
                    }
                }.listRowBackground(palette.surface)
                Section {
                    ForEach(draft.books, id: \.workKey) { book in
                        SeriesReadSelectionRow(book: book, selected: draft.selected.contains(book.workKey)) {
                            draft.toggle(book.workKey)
                        }
                    }
                }.listRowBackground(palette.surface)
                if let saveError { Section { Text(saveError).foregroundStyle(.red) }.listRowBackground(palette.surface) }
            }.scrollContentBackground(.hidden).listenerPage()
            .navigationTitle("Mark books read").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.accessibilityIdentifier("series-read-cancel") }
                ToolbarItem(placement: .confirmationAction) { Button("Save") { save() }.accessibilityIdentifier("series-read-save").disabled(draft.selected.isEmpty || session.isLoading) }
            }
        }
        .task { draft.merge(store.books.map(\.sourceSeed) + known + [seed], seed: seed); lookup() }
        .onChange(of: session.books) { _, books in draft.merge(books, seed: seed) }
        .onDisappear { session.cancel() }
    }
    private func lookup() { session.search(SearchRanking.shared.seriesName(series: seed.series)) }
    private func save() {
        do { let undo = try store.markSeriesReadWithUndo(draft.selectedBooks); onUndoAvailable(undo); onSaved(draft.books); dismiss() }
        catch { saveError = "Could not save read books: " + error.localizedDescription }
    }
}

private struct SeriesReadSelectionRow: View {
    let book: SourceBook
    let selected: Bool
    let action: () -> Void
    @Environment(\.listenerPalette) private var palette
    private var selectionTraits: AccessibilityTraits { selected ? .isSelected : [] }
    private var selectionLabel: String { book.title + ", " + (book.series ?? "") }

    var body: some View {
        Button(action: action) { rowContent }
            .buttonStyle(.plain)
            .accessibilityLabel(selectionLabel)
            .accessibilityIdentifier("series-read-" + book.bookID)
            .accessibilityValue(selected ? "Selected" : "Not selected")
            .accessibilityAddTraits(selectionTraits)
    }
    private var rowContent: some View {
        HStack(spacing: 12) {
            Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                .font(.system(size: 24)).foregroundStyle(palette.primary)
            VStack(alignment: .leading, spacing: 3) {
                Text(book.title).font(ListenerTypography.titleSmall).foregroundStyle(palette.onSurface)
                Text(book.series ?? "").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
            }
            Spacer(minLength: 0)
        }.padding(.vertical, 4).contentShape(Rectangle())
    }
}
