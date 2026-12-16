import SwiftUI

struct LibbyLibraryView: View {
    let preferences: UserDefaults
    @State private var announcements = TerminalAccessibilityAnnouncer()
    @State private var active = false
    @State private var query = ""
    @State private var submitted = ""
    @State private var results: [LibbyLibrary] = []
    @State private var selected: [LibbyLibrary] = []
    @State private var requests = SourceRequestLifecycle()
    @State private var resolving: String?
    @State private var error: String?
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        ListenerList {
            Section {
                ForEach(selected) { library in
                    HStack(spacing: 12) {
                        details(library)
                        Spacer()
                        if selected.count > 1 {
                            Button(role: .destructive) { remove(library) } label: {
                                Image(systemName: "minus.circle").frame(width: 44, height: 44)
                            }
                            .buttonStyle(.borderless)
                            .accessibilityLabel("Remove \(library.name) from search")
                            .disabled(requests.busy)
                        }
                    }
                }
            } header: {
                Text("Search these libraries")
            } footer: {
                Text("Removing a library from search keeps your cards, loans and downloads.")
            }
            if let error { Section { Text(error).foregroundStyle(.red) } }
            Section("Add a library") {
                if requests.busy && resolving == nil { ProgressView("Finding libraries…") }
                if results.isEmpty && !requests.busy && error == nil {
                    Text(submitted.isEmpty ? "Search by library name or nearby city." : "No libraries found. Try another name or city.")
                        .foregroundStyle(palette.onSurfaceVariant)
                }
                ForEach(results) { library in
                    let added = selected.contains { $0.key == library.key }
                    Button { choose(library) } label: {
                        HStack(spacing: 12) {
                            details(library)
                            Spacer()
                            if resolving == library.key { ProgressView() }
                            else { Image(systemName: added ? "checkmark" : "plus.circle") }
                        }.frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .disabled(requests.busy || added)
                    .accessibilityValue(added ? "Selected" : "Add to search")
                }
            }
        }
        .listStyle(.insetGrouped)
        .navigationTitle("Libby libraries")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "Library name or city")
        .onSubmit(of: .search, search)
        .onChange(of: query) { _, _ in
            guard resolving == nil else { return }
            requests.cancel()
            announcements.cancel()
            results = []
            submitted = ""
            error = nil
        }
        .onAppear { active = true; reload() }
        .onReceive(NotificationCenter.default.publisher(for: UserDefaults.didChangeNotification, object: preferences)) { _ in reload() }
        .onDisappear { active = false; announcements.cancel(); requests.cancel(); resolving = nil }
    }

    private func details(_ library: LibbyLibrary) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(library.name).multilineTextAlignment(.leading)
            if !library.location.isEmpty {
                Text(library.location).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
            }
        }
    }

    private func reload() { selected = LibbyLibrary.selectedLibraries(in: preferences) }

    private func search() {
        guard resolving == nil else { return }
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard term.count >= 2 else { error = "Enter at least two characters."; return }
        let operation = announcements.begin()
        error = nil
        results = []
        submitted = term
        requests.start(operation: { try await LibbyLibraryDirectory().search(term) }) { result in
            switch result {
            case .success(let found):
                results = found
                announcements.finish(operation, message: "\(found.count) libraries found.", visible: active)
            case .failure:
                error = "Libraries couldn’t be loaded. Search again."
                announcements.finish(operation, message: error ?? "", visible: active)
            }
        }
    }

    private func choose(_ library: LibbyLibrary) {
        let operation = announcements.begin()
        resolving = library.key
        error = nil
        requests.start(operation: { try await LibbyLibraryDirectory().resolve(library) }) { result in
            resolving = nil
            do {
                let verified = try result.get()
                try verified.add(in: preferences, replacing: library.key)
                reload()
                results = LibbyLibrary.distinct(results.map { $0.key == library.key ? verified : $0 })
                announcements.finish(operation, message: "Added \(verified.name) to search.", visible: active)
            } catch {
                self.error = "Couldn’t verify this library. Try again."
                announcements.finish(operation, message: self.error ?? "", visible: active)
            }
        }
    }

    private func remove(_ library: LibbyLibrary) {
        let operation = announcements.begin()
        do {
            try library.remove(in: preferences)
            reload()
            announcements.finish(operation, message: "Removed \(library.name) from search.", visible: active)
        } catch { self.error = "Couldn’t save your libraries. Try again." }
    }
}
