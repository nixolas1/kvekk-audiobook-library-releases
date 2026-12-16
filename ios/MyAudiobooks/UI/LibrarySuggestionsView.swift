import SwiftUI

/// Toolbar content. The Library owns placement alongside sort and hides it while arranging shelves.
struct LibrarySuggestionsButton: View {
    @Environment(LibraryStore.self) private var store
    @AppStorage(LibrarySuggestionsPreference.key) private var enabled = LibrarySuggestionsPreference.defaultValue

    var body: some View {
        if enabled && store.presentedLibraryBooks.contains(where: { !$0.isReadStatusOnly }) {
            NavigationLink {
                LibrarySuggestionsView()
            } label: {
                Label("Suggestions", systemImage: "sparkles").labelStyle(.iconOnly)
            }
            .accessibilityIdentifier("librarySuggestions.open")
        }
    }
}

private struct LibrarySuggestionsView: View {
    @Environment(LibraryStore.self) private var store
    @Environment(PlaybackService.self) private var player
    @Environment(SourceCatalog.self) private var catalog
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    @AppStorage(LibrarySuggestionsPreference.key) private var enabled = LibrarySuggestionsPreference.defaultValue

    @State private var mode = LibrarySuggestionMode.next
    @State private var query = ""
    @State private var seedID: String?
    @State private var choosingSeed = false
    @State private var request: UUID?
    @State private var result: LibrarySuggestionResult?
    @State private var failure: String?
    @State private var reviewing = false
    @State private var savedName: String?
    @State private var editingBook: LibraryBook?
    @FocusState private var typing: Bool

    private var modelReady: Bool { enabled && LibrarySuggestionModel.status == .ready }
    private var seed: LibraryBook? { store.presentedLibraryBooks.first { $0.id == seedID && !$0.isReadStatusOnly } }
    private var automatic: Bool { mode == .next || mode == .short || mode == .resume || mode == .similar }
    private var canSubmit: Bool {
        guard enabled, request == nil, !mode.needsModel || modelReady, !mode.needsBook || seed != nil else { return false }
        return mode != .mood || !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        // Capture the task's ID here so a cancelled, earlier task cannot
        // consume a new request during the initial navigation transition.
        let submitted = request
        List {
            if enabled {
                Section {
                    modes
                    inputs
                    if request != nil {
                        ProgressView(mode.needsModel ? "Working on this device…" : "Checking your library…")
                    } else if let failure {
                        Text(failure).foregroundStyle(palette.onSurfaceVariant)
                        Button("Try again", action: suggest).disabled(!canSubmit)
                    } else if result == nil && !automatic {
                        Button(actionTitle, action: suggest).disabled(!canSubmit)
                    }
                }
                .listRowBackground(palette.surface)
                if let result { outcome(result) }
            }
        }
        .listenerPage()
        .navigationTitle("Suggestions")
        .navigationBarTitleDisplayMode(.inline)
        .scrollDismissesKeyboard(.interactively)
        .sheet(isPresented: $choosingSeed) {
            LibrarySuggestionsSeedPicker(selection: $seedID, summary: mode == .summary)
        }
        .sheet(item: $editingBook) { book in
            LibraryBookListPicker(store: store, bookID: book.id)
        }
        .sheet(isPresented: $reviewing) {
            if let result {
                LibrarySuggestionsReview(result: result) { savedName = $0 }
            }
        }
        .onChange(of: enabled) { _, value in
            if !value { reset(); dismiss() }
        }
        .onChange(of: modelReady) { _, ready in
            if !ready && mode.needsModel { select(.next) }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { request = nil }
            else if automatic && result == nil { suggest() }
        }
        .onChange(of: seedID) { _, chosen in
            guard mode.needsBook, chosen != nil else { return }
            reset()
            if mode == .similar { suggest() }
        }
        .onAppear {
            if !enabled { dismiss() }
            else if mode.needsModel && !modelReady { select(.next) }
        }
        .onDisappear { request = nil }
        .task(id: submitted) {
            guard !Task.isCancelled else { return }
            if let submitted { await run(submitted) }
            else if automatic && failure == nil { suggest() }
        }
    }

    private var modes: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(LibrarySuggestionMode.available(modelReady: modelReady), id: \.self) { option in
                    ListenerChip(title: option.rawValue, selected: mode == option) { select(option) }
                }
            }
            .padding(.horizontal, 16)
        }
        .scrollIndicators(.hidden)
        .listRowInsets(EdgeInsets(top: 0, leading: 0, bottom: 0, trailing: 0))
        .listRowBackground(Color.clear)
    }

    @ViewBuilder private var inputs: some View {
        if mode == .list || mode == .mood {
            HStack {
                TextField(mode == .list ? "Keyword (optional)" : "Your mood, like cozy and slow", text: $query)
                    .focused($typing).submitLabel(.search).autocorrectionDisabled()
                    .onSubmit(suggest)
                    .onChange(of: query) { _, text in
                        guard mode == .list || mode == .mood else { return }
                        if text.count > 60 { query = String(text.prefix(60)) }
                        reset()
                    }
                if !query.isEmpty {
                    Button("Clear", systemImage: "xmark.circle.fill") { query = "" }
                        .labelStyle(.iconOnly).buttonStyle(.borderless).foregroundStyle(palette.onSurfaceVariant)
                        .frame(minWidth: 44, minHeight: 44)
                }
            }
        }
        if mode.needsBook {
            Button { choosingSeed = true } label: {
                HStack {
                    if let seed {
                        LibrarySuggestionRow(book: seed, reason: "")
                        Spacer(minLength: 8)
                        Text("Change").font(.subheadline)
                    } else {
                        Text(mode == .summary ? "Choose a book to summarize" : "Choose a book to match")
                        Spacer()
                        Image(systemName: "chevron.right").font(.footnote)
                    }
                }.frame(minHeight: 44).contentShape(Rectangle())
            }
        }
    }

    private var actionTitle: String {
        switch mode {
        case .list: return "Build list"
        case .mood: return "Match my mood"
        case .summary: return "Summarize description"
        default: return "Show suggestions"
        }
    }

    @ViewBuilder private func outcome(_ result: LibrarySuggestionResult) -> some View {
        let ids = Set(result.picks.map(\.id))
        let current = Dictionary(uniqueKeysWithValues: store.presentedLibraryBooks
            .filter { ids.contains($0.id) && !$0.isReadStatusOnly }.map { ($0.id, $0) })
        let available = result.picks.filter { current[$0.id] != nil }
        Section {
            if !result.detail.isEmpty {
                Text(result.detail).font(mode == .summary ? .body : .subheadline)
                    .foregroundStyle(mode == .summary ? palette.onSurface : palette.onSurfaceVariant)
            }
            if available.count < result.picks.count {
                Text("Some books are no longer in your library.").foregroundStyle(palette.onSurfaceVariant)
            }
            if mode == .list && !available.isEmpty {
                if let savedName {
                    Label("Saved “\(savedName)”", systemImage: "checkmark")
                } else {
                    Button("Save list", systemImage: "text.badge.plus") { reviewing = true }
                        .accessibilityIdentifier("librarySuggestions.review")
                }
            }
            ForEach(available) { pick in
                if let book = current[pick.id] {
                    // Push on this stack. Returning never reissues the request or clears the draft.
                    NavigationLink {
                        BookDetailView(book: book, store: store, player: player,
                                       showPlayer: Binding(get: { false }, set: { if $0 { openPlayer() } }),
                                       catalog: catalog)
                    } label: {
                        if mode == .summary { Text("Open book details") }
                        else { LibrarySuggestionRow(book: book, reason: pick.reason) }
                    }
                    .swipeActions {
                        Button("Book lists", systemImage: "text.badge.plus") { editingBook = book }
                    }
                    .accessibilityAction(named: "Book lists") { editingBook = book }
                }
            }
        } header: {
            Text(result.title).textCase(nil).font(.headline).foregroundStyle(palette.onSurface)
                .accessibilityIdentifier("librarySuggestions.resultHeading")
        }
        .listRowBackground(palette.surface)
    }

    private func select(_ option: LibrarySuggestionMode) {
        guard option != mode else { return }
        typing = false
        mode = option
        query = ""
        seedID = nil
        reset()
        if automatic { suggest() }
    }

    private func reset() {
        request = nil
        result = nil
        savedName = nil
        failure = nil
    }

    private func suggest() {
        guard canSubmit, scenePhase == .active, result == nil else { return }
        typing = false
        failure = nil
        request = UUID()
    }

    private func run(_ id: UUID) async {
        guard enabled, scenePhase == .active, id == request, !Task.isCancelled else { return }
        let mode = self.mode, query = self.query, seedID = self.seedID
        let books = store.presentedLibraryBooks.compactMap { book -> LibrarySuggestionBook? in
            guard mode != .summary || book.id == seedID else { return nil }
            return LibrarySuggestionBook(book, for: mode, companion: store.libraryCompanions[book.id])
        }
        let follows = mode == .next || mode == .list ? store.follows : []
        let worker = Task.detached(priority: .userInitiated) {
            try Task.checkCancellation()
            let engine = LibrarySuggestionEngine(books: books, follows: follows)
            return try await engine.suggest(mode, query: query, seedID: seedID) {
                try await LibrarySuggestionModel.generate($0)
            }
        }
        defer { if request == id { request = nil } }
        do {
            let outcome = try await withTaskCancellationHandler {
                try await worker.value
            } onCancel: { worker.cancel() }
            guard request == id, enabled, !Task.isCancelled else { return }
            result = outcome
        } catch is CancellationError {
            return
        } catch {
            if request == id { failure = "Suggestions couldn’t load. Try again." }
        }
    }
}

struct LibrarySuggestionRow: View {
    let book: LibraryBook
    let reason: String
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        HStack(spacing: 12) {
            // Opting in to on-device suggestions must not fetch cover URLs.
            BookArtwork(title: book.title, coverURL: nil, bookID: book.id, compactPlaceholder: true)
                .frame(width: 48, height: 64)
            VStack(alignment: .leading, spacing: 4) {
                Text(book.title).font(ListenerTypography.titleMedium).foregroundStyle(palette.onSurface).lineLimit(2)
                let author = book.author.trimmingCharacters(in: .whitespacesAndNewlines)
                if !author.isEmpty && author.localizedCaseInsensitiveCompare("Unknown author") != .orderedSame {
                    Text(author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant).lineLimit(2)
                }
                if !reason.isEmpty { Text(reason).font(.footnote).foregroundStyle(palette.primary) }
            }
            .multilineTextAlignment(.leading)
        }.accessibilityElement(children: .combine)
    }
}

private struct LibrarySuggestionsSeedPicker: View {
    @Environment(LibraryStore.self) private var store
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    @Binding var selection: String?
    let summary: Bool
    @State private var filter = ""

    var body: some View {
        let text = filter.trimmingCharacters(in: .whitespacesAndNewlines)
        let matches = store.presentedLibraryBooks.filter { book in
            !book.isReadStatusOnly && (text.isEmpty || book.title.localizedStandardContains(text) ||
                                       book.author.localizedStandardContains(text))
        }
        NavigationStack {
            List(matches, id: \.id) { book in
                Button {
                    selection = book.id
                    dismiss()
                } label: {
                    LibrarySuggestionRow(book: book, reason: "")
                }
                .buttonStyle(.plain)
                .listRowBackground(palette.surface)
                .accessibilityAddTraits(selection == book.id ? .isSelected : [])
            }
            .listenerPage()
            .overlay { if matches.isEmpty { ContentUnavailableView.search(text: text) } }
            .searchable(text: $filter, prompt: "Title or author")
            .navigationTitle(summary ? "Book to summarize" : "Book to match")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
}
