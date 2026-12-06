import SwiftUI

struct LibbyLibraryView: View {
    let preferences: UserDefaults
    @State private var announcements = TerminalAccessibilityAnnouncer()
    @State private var active = false
    @State private var query = ""
    @State private var results: [LibbyLibrary] = []
    @State private var selected: LibbyLibrary = .deichman
    @State private var requests = SourceRequestLifecycle()
    private var busy: Bool { requests.busy }
    @State private var error: String?
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        List {
            Section { LabeledContent("Current library", value: selected.name); Text("Choose where to find audiobooks. Borrowing and holds open in Libby with your library card.").foregroundStyle(palette.onSurfaceVariant) }
            Section {
                if busy { ProgressView("Checking libraries…") }
                if let error { Text(error).foregroundStyle(.red) }
            }
            Section("Libraries") {
                ForEach(results) { library in
                    Button { choose(library) } label: {
                        HStack { VStack(alignment: .leading) { Text(library.name); Text(library.location).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) }; Spacer(); if selected.key == library.key { Image(systemName: "checkmark") } }
                    }.disabled(busy)
                }
                if results.isEmpty && !busy { Text("Search by library name or nearby city.").foregroundStyle(palette.onSurfaceVariant) }
            }
        }.listStyle(.insetGrouped).navigationTitle("Choose a Library").navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, prompt: "Library Name or City").onSubmit(of: .search, search)
            .onAppear { active = true; selected = LibbyLibrary.selected(in: preferences) }.onDisappear { active = false; announcements.cancel(); requests.cancel() }
    }
    private func search() {
        let submitted = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard submitted.count >= 2 else { requests.cancel(); announcements.cancel(); return }
        let operation = announcements.begin()
        error = nil; results = []
        requests.start(operation: { try await LibbyLibraryDirectory().search(submitted) }) { result in
            switch result {
            case .success(let found): results = found; announcements.finish(operation, message: "\(found.count) libraries found.", visible: active)
            case .failure(let failure): error = failure.localizedDescription; announcements.finish(operation, message: "Libraries couldn’t be loaded. Search again.", visible: active)
            }
        }
    }
    private func choose(_ library: LibbyLibrary) {
        let operation = announcements.begin()
        error = nil
        requests.start(operation: { try await LibbyLibraryDirectory().resolve(library) }) { result in
            do {
                let verified = try result.get()
                try verified.save(in: preferences)
                selected = verified
                announcements.finish(operation, message: "Selected " + verified.name + ".", visible: active)
            } catch { self.error = error.localizedDescription; announcements.finish(operation, message: "Library couldn’t be selected. Try again.", visible: active) }
        }
    }
}
