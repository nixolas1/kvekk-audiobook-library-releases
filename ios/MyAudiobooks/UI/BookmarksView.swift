import SwiftUI

private struct BookmarkDraft: Identifiable {
    let id = UUID()
    let bookID: String
    let location: PlaybackLocation
    var bookmarkID: String? = nil
    var title = ""
    var note = ""
}
struct BookmarksView: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var player: PlaybackService
    @Bindable var store: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @State private var draft: BookmarkDraft?
    @State private var deleting: LibraryBookmark?
    @State private var error: String?
    @State private var marks: [LibraryBookmark] = []
    private var snapshotKey: String { "\(player.currentBookID ?? ""):\(store.stateRevision)" }
    var body: some View {
        List {
            if marks.isEmpty { ContentUnavailableView("No Bookmarks", systemImage: "bookmark", description: Text("Save a listening moment with a name and optional note.")).listRowBackground(palette.surface) }
            ForEach(marks) { mark in
                VStack(alignment: .leading, spacing: 8) {
                    Button {
                        player.seek(trackIndex: mark.trackIndex, positionSeconds: mark.positionSeconds, action: "bookmark"); dismiss()
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(mark.title).font(.headline)
                            Text(positionLabel(bookID: mark.bookID, location: .init(trackIndex: mark.trackIndex, positionSeconds: mark.positionSeconds))).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                            if !mark.note.isEmpty { Text(mark.note).font(.body).foregroundStyle(palette.onSurfaceVariant) }
                        }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityHint("Return to this listening position")
                    HStack(spacing: 16) {
                        Button("Edit", systemImage: "pencil") { draft = BookmarkDraft(bookID: mark.bookID, location: .init(trackIndex: mark.trackIndex, positionSeconds: mark.positionSeconds), bookmarkID: mark.id, title: mark.title, note: mark.note) }
                            .frame(minHeight: 44).accessibilityLabel("Edit \(mark.title)")
                        Button("Delete", systemImage: "trash", role: .destructive) { deleting = mark }
                            .foregroundStyle(.red).frame(minHeight: 44).accessibilityLabel("Delete \(mark.title)")
                    }.buttonStyle(.borderless)
                }.padding(.vertical, 4).listRowBackground(palette.surface)
            }
        }.listenerPage().navigationTitle("Bookmarks")
            .toolbar { ToolbarItem(placement: .primaryAction) { Button("Add Bookmark", systemImage: "plus") {
                guard let id = player.currentBookID else { return }
                let location = player.currentLocation
                draft = BookmarkDraft(bookID: id, location: location,
                                      title: BookmarkPositionPresentation.defaultTitle(location: location, chapters: player.chapters))
            }.disabled(player.currentBookID == nil) } }
            .task(id: snapshotKey) { refresh() }
            .sheet(item: $draft, onDismiss: { refresh() }) { value in
                BookmarkEditor(draft: value, positionLabel: positionLabel(bookID: value.bookID, location: value.location)) { title, note in
                    if let id = value.bookmarkID { try store.updateBookmark(id: id, title: title, note: note) }
                    else { try store.addBookmark(bookID: value.bookID, trackIndex: value.location.trackIndex, positionSeconds: value.location.positionSeconds, note: note, title: title) }
                }
            }
            .confirmationDialog("Delete Bookmark?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), titleVisibility: .visible) {
                Button("Delete Bookmark", role: .destructive) { if let deleting { do { try store.removeBookmark(id: deleting.id); refresh() } catch { self.error = error.localizedDescription } }; deleting = nil }
                Button("Cancel", role: .cancel) { deleting = nil }
            } message: { Text("This removes the saved listening moment and note. The audiobook is kept.") }
            .alert("Bookmark Action Couldn’t Finish", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) { Button("OK") {} } message: { Text(error ?? "") }
    }
    private func positionLabel(bookID: String, location: PlaybackLocation) -> String {
        BookmarkPositionPresentation.label(location: location, chapters: player.currentBookID == bookID ? player.chapters : [])
    }
    private func refresh() { marks = player.currentBookID.map { store.bookmarks(for: $0) } ?? [] }
}
private struct BookmarkEditor: View {
    let draft: BookmarkDraft
    let save: (String, String) throws -> Void
    let positionLabel: String
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    @State private var title: String
    @State private var note: String
    @State private var error: String?
    @State private var discard = false
    @FocusState private var nameFocused: Bool
    init(draft: BookmarkDraft, positionLabel: String, save: @escaping (String, String) throws -> Void) {
        self.draft = draft; self.positionLabel = positionLabel; self.save = save; _title = State(initialValue: draft.title); _note = State(initialValue: draft.note)
    }
    private var dirty: Bool { title != draft.title || note != draft.note }
    var body: some View {
        NavigationStack {
            ListenerFlow {
                Section("Listening Position") { Text(positionLabel) }
                Section("Name") { TextField("Bookmark Name", text: $title).focused($nameFocused).accessibilityIdentifier("bookmark-name").onChange(of: title) { _, value in title = String(value.prefix(80)) } }
                Section("Note") { TextField("Optional Note", text: $note, axis: .vertical).lineLimit(4...8).onChange(of: note) { _, value in note = String(value.prefix(500)) } }
            }.navigationTitle(draft.bookmarkID == nil ? "New Bookmark" : "Edit Bookmark").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { if dirty { discard = true } else { dismiss() } } }
                    ToolbarItem(placement: .confirmationAction) { Button("Save") { do { try save(title, note); dismiss() } catch { self.error = error.localizedDescription } }.buttonStyle(.borderedProminent).foregroundStyle(palette.onPrimary) }
                }
        }.task(id: draft.id) { await Task.yield(); guard !Task.isCancelled else { return }; nameFocused = true }
            .interactiveDismissDisabled(dirty)
            .alert("Bookmark Couldn’t Be Saved", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
                Button("OK", role: .cancel) { error = nil }
            } message: {
                Text((error ?? "") + "\n\nYour changes are still here. Try saving again.")
            }
            .confirmationDialog("Discard Changes?", isPresented: $discard, titleVisibility: .visible) {
                Button("Discard Changes", role: .destructive) { dismiss() }
                Button("Keep Editing", role: .cancel) {}
            }
    }
}

/// Labels only known chapter ranges. Saving or editing never invokes playback transport.
enum BookmarkPositionPresentation {
    static func label(location: PlaybackLocation, chapters: [PlaybackChapter]) -> String {
        let (name, time) = position(location: location, chapters: chapters)
        return "\(name), \(time)"
    }

    static func defaultTitle(location: PlaybackLocation, chapters: [PlaybackChapter]) -> String {
        "Bookmark at " + position(location: location, chapters: chapters).time
    }

    private static func position(location: PlaybackLocation, chapters: [PlaybackChapter]) -> (name: String, time: String) {
        if location.positionSeconds.isFinite,
           let index = PlaybackTimeline.chapterIndex(chapters: chapters, track: location.trackIndex, seconds: location.positionSeconds) {
            let chapter = chapters[index]
            if location.positionSeconds >= chapter.startSeconds, location.positionSeconds <= chapter.endSeconds,
               !chapter.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return (chapter.title, clockLabel(location.positionSeconds - chapter.startSeconds))
            }
        }
        return (location.fileLabel, clockLabel(location.positionSeconds))
    }
}
