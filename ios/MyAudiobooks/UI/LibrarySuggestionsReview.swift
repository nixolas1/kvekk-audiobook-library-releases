import SwiftUI

/// Only Save mutates the library. Cancelling the sheet or a failed save leaves all memberships alone.
struct LibrarySuggestionDraft {
    var name: String
    let ids: [String]
    private(set) var selected: Set<String>

    init(_ result: LibrarySuggestionResult) {
        name = result.title
        ids = result.picks.map(\.id)
        selected = Set(ids)
    }

    var nameError: String? {
        do { _ = try LibraryList.normalizedName(name); return nil }
        catch { return error.localizedDescription }
    }

    mutating func toggle(_ id: String) {
        guard ids.contains(id) else { return }
        if !selected.insert(id).inserted { selected.remove(id) }
    }

    mutating func retain(_ available: [String]) { selected.formIntersection(available) }

    @MainActor func save(in store: LibraryStore) throws -> LibraryList {
        guard selected.isSubset(of: Set(store.presentedLibraryBooks.filter { !$0.isReadStatusOnly }.map(\.id))) else {
            throw LibraryError.missingBook
        }
        return try store.createLibraryList(name: name, bookIDs: selected)
    }
}

struct LibrarySuggestionsReview: View {
    @Environment(LibraryStore.self) private var store
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    @AppStorage(LibrarySuggestionsPreference.key) private var enabled = LibrarySuggestionsPreference.defaultValue
    @State private var draft: LibrarySuggestionDraft
    @State private var failure: String?
    let saved: (String) -> Void

    init(result: LibrarySuggestionResult, saved: @escaping (String) -> Void) {
        _draft = State(initialValue: LibrarySuggestionDraft(result))
        self.saved = saved
    }

    var body: some View {
        let ids = Set(draft.ids)
        let byID = Dictionary(uniqueKeysWithValues: store.presentedLibraryBooks
            .filter { ids.contains($0.id) && !$0.isReadStatusOnly }.map { ($0.id, $0) })
        let books = draft.ids.compactMap { byID[$0] }
        NavigationStack {
            Form {
                Section {
                    TextField("List name", text: $draft.name).submitLabel(.done)
                        .onChange(of: draft.name) { failure = nil }
                } footer: {
                    if let failure { Text(failure).foregroundStyle(.red) }
                    else if !draft.name.isEmpty, let error = draft.nameError { Text(error).foregroundStyle(.red) }
                }
                .listRowBackground(palette.surface)
                Section {
                    ForEach(books, id: \.id) { book in
                        let selected = draft.selected.contains(book.id)
                        Button {
                            draft.toggle(book.id)
                            failure = nil
                        } label: {
                            HStack(spacing: 12) {
                                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                                    .font(.title3).accessibilityHidden(true)
                                LibrarySuggestionRow(book: book, reason: "")
                            }
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            .contentShape(Rectangle())
                        }
                        .accessibilityAddTraits(selected ? .isSelected : [])
                    }
                } header: {
                    Text(draft.selected.count == 1 ? "1 book selected" : "\(draft.selected.count) books selected")
                        .foregroundStyle(palette.onSurfaceVariant)
                } footer: {
                    if books.count < draft.ids.count {
                        Text("Books removed from your library are left out.").foregroundStyle(palette.onSurfaceVariant)
                    }
                }
                .listRowBackground(palette.surface)
            }
            .listenerPage()
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("Save list")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        guard enabled else { return }
                        do {
                            let list = try draft.save(in: store)
                            saved(list.name)
                            dismiss()
                        } catch { failure = error.localizedDescription }
                    }
                    .disabled(!enabled || draft.selected.isEmpty || draft.nameError != nil)
                    .accessibilityIdentifier("librarySuggestions.save")
                }
            }
            .onChange(of: books.map(\.id), initial: true) { _, ids in draft.retain(ids) }
            .onChange(of: enabled) { _, value in if !value { dismiss() } }
        }
    }
}
