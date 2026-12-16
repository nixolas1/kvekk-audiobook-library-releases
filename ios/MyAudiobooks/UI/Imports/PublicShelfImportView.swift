import SwiftUI

struct PublicShelfImportView: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var terminal = TerminalAccessibilityAnnouncer()
    @State private var terminalToken: UUID?
    @State private var announcementVisible = false
    @Environment(\.scenePhase) private var scenePhase
    @State private var service: PublicShelfImportService
    let onImport: ([PublicShelfEntry]) throws -> PublicShelfImportResult
    init(spec: PublicLibrarySpec, defaults: UserDefaults = .standard, client: PublicShelfClient = PublicShelfClient(),
         onImport: @escaping ([PublicShelfEntry]) throws -> PublicShelfImportResult) {
        _service = State(initialValue: PublicShelfImportService(spec: spec, defaults: defaults, client: client))
        self.onImport = onImport
    }
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ListenerList {
            Section {
                Text("Import books from your public shelves. Existing audio, listening progress and completion stay as they are.")
                    .font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                VStack(alignment: .leading, spacing: 6) {
                    Text("Goodreads user ID").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                    TextField("Profile URL or user ID", text: Binding(get: { service.profileInput }, set: { terminal.cancel(); terminalToken = nil; service.changeProfile($0) }))
                        .textContentType(.URL).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                        .disabled(service.isLoading).accessibilityIdentifier("public-shelf-profile")
                        .accessibilityLabel("Goodreads user ID")
                }
                Text("Public profiles only. No password needed.").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                Picker("Shelf", selection: Binding(get: { service.shelf }, set: { terminal.cancel(); terminalToken = nil; service.changeShelf($0) })) {
                    ForEach(service.spec.shelves, id: \.self) { Text(shelfLabel($0)).tag($0) }
                }.disabled(service.isLoading).accessibilityIdentifier("public-shelf-shelf")
                Button(service.isLoading ? "Loading shelf…" : "Load shelf") { terminalToken = terminal.begin(); service.load(); if !service.isLoading { announceResult() } }
                    .disabled(service.isLoading || service.profileInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("public-shelf-load")
                if service.isLoading {
                    ProgressView("Loading Public Shelf")
                    Button("Cancel loading") { terminal.cancel(); terminalToken = nil; service.cancel() }.accessibilityIdentifier("public-shelf-cancel")
                }
                if let status = service.status {
                    Text(status).font(ListenerTypography.bodyMedium).foregroundStyle(service.incomplete ? Color.orange : Color.secondary)
                        .accessibilityIdentifier("public-shelf-status")
                }
            }
            if !service.entries.isEmpty {
                Section {
                    if dynamicTypeSize.isAccessibilitySize {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("\(service.selected.count) selected")
                            Button(service.selected.count == service.entries.count ? "Clear selection" : "Select all") { service.toggleAll() }
                                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                .contentShape(Rectangle())
                        }.frame(maxWidth: .infinity, alignment: .leading)
                    } else {
                        HStack {
                            Text("\(service.selected.count) selected")
                            Spacer()
                            Button(service.selected.count == service.entries.count ? "Clear selection" : "Select all") { service.toggleAll() }
                                .frame(minHeight: 44)
                        }
                    }
                    ForEach(service.entries) { entry in
                        Button { service.toggle(entry.id) } label: {
                            HStack(alignment: .top, spacing: 12) {
                                Image(systemName: service.selected.contains(entry.id) ? "checkmark.circle.fill" : "circle")
                                    .frame(minWidth: 44, minHeight: 44)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(entry.book.title).foregroundStyle(palette.onSurface)
                                    Text(entry.book.author).font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                                    if let rating = entry.userRating { Text("Your rating: \(rating) of 5").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) }
                                }.frame(maxWidth: .infinity, alignment: .leading)
                            }.frame(minHeight: 44).contentShape(Rectangle())
                        }.buttonStyle(.plain).accessibilityIdentifier("public-shelf-book-" + entry.book.bookID).accessibilityValue(service.selected.contains(entry.id) ? "Selected" : "Not selected")
                    }
                } header: { Text("Choose books") } footer: {
                    Text("New books from Read will be marked finished. Books already in your library are kept unchanged. Audio is not downloaded.")
                }
                Section {
                    Button("Import \(service.selected.count) \(service.selected.count == 1 ? "book" : "books")") {
                        terminalToken = terminal.begin()
                        do {
                            let result = try onImport(service.selectedEntries)
                            service.imported(added: result.added, alreadyPresent: result.alreadyPresent)
                        } catch { service.importFailed() }
                        announceResult()
                    }.disabled(service.isLoading || service.selected.isEmpty).accessibilityIdentifier("public-shelf-import")
                }
            }
        }.navigationTitle(service.spec.sourceName + " library").navigationBarTitleDisplayMode(.inline)
            .onAppear { announcementVisible = true }
            .onChange(of: service.isLoading) { wasLoading, loading in if wasLoading && !loading { announceResult() } }
            .onChange(of: scenePhase) { _, phase in if phase != .active { terminal.cancel(); terminalToken = nil } }
            .onDisappear { announcementVisible = false; terminal.cancel(); terminalToken = nil; service.cancel() }
    }
    private func announceResult() {
        guard let token = terminalToken, let status = service.status else { return }
        terminalToken = nil
        terminal.finish(token, message: status, visible: announcementVisible && scenePhase == .active)
    }
    private func shelfLabel(_ value: String) -> String {
        switch value { case "to-read": return "Want to read"; case "currently-reading": return "Reading"; case "read": return "Read"; default: return value.replacingOccurrences(of: "-", with: " ") }
    }
}
