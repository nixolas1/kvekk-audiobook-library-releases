import SwiftUI

struct LibraryListSelector: View {
    let store: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerPalette) private var palette
    @State private var creating = false
    @State private var editing: LibraryList?
    @State private var deleting: LibraryList?
    @State private var error: String?

    private var counts: [String: Int] {
        var result: [String: Int] = [:]
        for book in store.presentedLibraryBooks {
            let ids = store.listIDs(for: book.id)
            if ids.isEmpty { result[LibraryList.unfiled.id, default: 0] += 1 }
            for id in ids { result[id, default: 0] += 1 }
        }
        return result
    }

    var body: some View {
        let totals = counts
        NavigationStack {
            ScrollView {
                LazyVStack(spacing: 8) {
                    choice(id: nil, name: "All lists", count: store.presentedLibraryBooks.count)
                    choice(id: LibraryList.unfiled.id, name: "Default", count: totals[LibraryList.unfiled.id] ?? 0)
                    ForEach(store.libraryLists) { list in
                        choice(id: list.id, name: list.name, count: totals[list.id] ?? 0, editable: list)
                    }
                }.padding(.horizontal, 24).padding(.vertical, 8)
            }
            .safeAreaInset(edge: .bottom) {
                Button("New list", systemImage: "plus") { creating = true }
                    .frame(maxWidth: .infinity, minHeight: 48).background(.bar)
            }
            .navigationTitle("Lists").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
            .sheet(isPresented: $creating) {
                LibraryListNameEditor { name in _ = try store.createLibraryList(name: name) }
            }
            .sheet(item: $editing) { list in
                LibraryListNameEditor(name: list.name) { name in try store.renameLibraryList(id: list.id, name: name) }
            }
            .confirmationDialog("Delete \(deleting?.name ?? "this list")?", isPresented: Binding(
                get: { deleting != nil }, set: { if !$0 { deleting = nil } }
            ), titleVisibility: .visible, presenting: deleting) { list in
                Button("Delete list", role: .destructive) {
                    do { try store.deleteLibraryList(id: list.id) }
                    catch { self.error = error.localizedDescription }
                }
            } message: { _ in
                Text("Books and audio stay in your library. Books with no other list return to Default.")
            }
            .alert("Lists", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
                Button("OK") { error = nil }
            } message: { Text(error ?? "") }
        }
        .presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
    }

    private func choice(id: String?, name: String, count: Int, editable: LibraryList? = nil) -> some View {
        let selected = store.selectedLibraryListID == id
        return HStack(spacing: 0) {
            Button {
                do { try store.selectLibraryList(id); dismiss() }
                catch { self.error = error.localizedDescription }
            } label: {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(name).font(.body.weight(.medium)).multilineTextAlignment(.leading)
                        Text(count == 1 ? "1 book" : "\(count) books").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                    }
                    Spacer(minLength: 0)
                    if selected { Image(systemName: "checkmark").foregroundStyle(palette.primary) }
                }
                .padding(.leading, 16).padding(.trailing, editable == nil ? 16 : 4).padding(.vertical, 12)
                .frame(maxWidth: .infinity, minHeight: 56).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel(name).accessibilityValue(count == 1 ? "1 book" : "\(count) books")
                .accessibilityAddTraits(selected ? .isSelected : [])
            if let list = editable {
                Menu {
                    Button("Rename", systemImage: "pencil") { editing = list }
                    Button("Delete list", systemImage: "trash", role: .destructive) { deleting = list }
                } label: { Image(systemName: "ellipsis").frame(width: 48, height: 48).contentShape(Rectangle()) }
                .accessibilityLabel("Options for \(list.name)")
            }
        }
        .background(selected ? palette.primaryContainer : palette.secondaryContainer, in: RoundedRectangle(cornerRadius: 12))
    }
}

struct LibraryBookListPicker: View {
    let store: LibraryStore
    let bookID: String
    @Environment(\.dismiss) private var dismiss
    @State private var selected: Set<String>
    @State private var additions: [String] = []
    @State private var creating = false
    @State private var error: String?

    init(store: LibraryStore, bookID: String) {
        self.store = store
        self.bookID = bookID
        _selected = State(initialValue: store.listIDs(for: bookID))
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(store.libraryLists) { list in
                        Button {
                            if selected.contains(list.id) { selected.remove(list.id) } else { selected.insert(list.id) }
                        } label: { listCheck(list.name, checked: selected.contains(list.id)) }
                            .accessibilityAddTraits(selected.contains(list.id) ? .isSelected : [])
                    }
                    ForEach(Array(additions.enumerated()), id: \.offset) { index, name in
                        Button { additions.remove(at: index) } label: { listCheck(name, checked: true) }
                            .accessibilityLabel("Remove new list \(name)").accessibilityAddTraits(.isSelected)
                    }
                    Button("New list", systemImage: "plus") { creating = true }.frame(minHeight: 44)
                } header: {
                    if let book = store.books.first(where: { $0.id == bookID }) {
                        Text(book.title).textCase(nil).font(.headline)
                    }
                } footer: {
                    Text("Choose any lists. With none selected, this book stays in Default.")
                }
                if let error { Text(error).foregroundStyle(.red) }
            }
            .navigationTitle("Book lists").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        do {
                            try store.setBookLists(bookID: bookID, listIDs: selected, creating: additions)
                            dismiss()
                        } catch {
                            selected.formIntersection(store.libraryLists.map(\.id))
                            self.error = error.localizedDescription
                        }
                    }
                }
            }
            .sheet(isPresented: $creating) { LibraryListNameEditor { additions.append($0) } }
        }.presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
    }

    private func listCheck(_ name: String, checked: Bool) -> some View {
        HStack(spacing: 12) {
            Image(systemName: checked ? "checkmark.circle.fill" : "circle").font(.title3).accessibilityHidden(true)
            Text(name).foregroundStyle(.primary).multilineTextAlignment(.leading)
        }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
    }
}

struct LibraryListNameEditor: View {
    let original: String
    let save: (String) throws -> Void
    @State private var name: String
    @State private var failure: String?
    @FocusState private var focused: Bool
    @Environment(\.dismiss) private var dismiss

    init(name: String = "", save: @escaping (String) throws -> Void) {
        original = name
        self.save = save
        _name = State(initialValue: name)
    }
    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("List name", text: $name).focused($focused)
                        .submitLabel(.done).onSubmit(commit).onChange(of: name) { failure = nil }
                } footer: {
                    if let failure { Text(failure).foregroundStyle(.red) }
                    else if !name.isEmpty, let validationError { Text(validationError).foregroundStyle(.red) }
                }
            }.navigationTitle(original.isEmpty ? "New list" : "Rename list")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) { Button("Save", action: commit).disabled(validationError != nil) }
                }
                .onAppear { focused = true }
        }.presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
    }
    private var validationError: String? {
        do { _ = try LibraryList.normalizedName(name); return nil }
        catch { return error.localizedDescription }
    }
    private func commit() {
        do {
            try save(LibraryList.normalizedName(name))
            dismiss()
        } catch { failure = error.localizedDescription }
    }
}
