import SwiftUI
import SharedCore

extension LibraryBook {
    var sourceSeed: SourceBook { SourceBook(libraryBook: self) }
}

struct BookCompactActions: View {
    @Environment(\.listenerPalette) private var palette
    let book: SourceBook
    @Bindable var store: LibraryStore
    var target: LibraryBook? = nil
    var showsCompletion = true
    @Environment(PlaybackService.self) private var player
    @Environment(\.audiobookshelfProgress) private var progress
    @State private var revision = 0
    @State private var error: String?
    @State private var resolvedID: String?
    @State private var cachedWorkKey = ""
    private var saved: LibraryBook? { target ?? store.books.first { $0.id == resolvedID } }
    private var matchKey: String {
        let id = book.recordingID + book.title + book.author
        guard showsCompletion, target == nil else { return id }
        return id + store.books.map { $0.id + $0.title + $0.author + ($0.series ?? "") }.joined(separator: "|")
    }
    private var verdict: String? { let _ = revision; let _ = store.stateRevision; return store.discoveryFeedback.first { $0["workKey"]?.string == cachedWorkKey }?["verdict"]?.string }
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    var body: some View {
        VStack(spacing: 8) {
            if showsCompletion, let saved {
                Button {
                    do {
                        try BookActionCoordinator.toggleFinished(saved, library: store, player: player, progress: progress)
                    } catch { self.error = error.localizedDescription }
                } label: {
                    Label(store.libraryFinished(saved) ? "Mark as not finished" : "Mark Finished Listening", systemImage: store.libraryFinished(saved) ? "checkmark.circle.fill" : "checkmark.circle").frame(minHeight: 44).contentShape(Rectangle())
                }
            }
            HStack(spacing: 8) {
                Text("Rate:").foregroundStyle(palette.onSurfaceVariant)
                feedback("liked", label: "Like", icon: "hand.thumbsup")
                feedback("disliked", label: "Dislike", icon: "hand.thumbsdown")
            }.frame(maxWidth: .infinity)
        }.font(ListenerTypography.sans(14))
            .task(id: matchKey) {
                let book = book, saved = showsCompletion && target == nil ? store.books.map { CatalogSearchLocalSnapshot(id: $0.id, book: $0.sourceSeed) } : []
                let worker = Task.detached(priority: .userInitiated) { (book.workKey, try SavedRecordingMatchProjection.uniqueID(for: book, in: saved)) }
                let result = await withTaskCancellationHandler { try? await worker.value } onCancel: { worker.cancel() }
                guard !Task.isCancelled, let result else { return }; cachedWorkKey = result.0; resolvedID = result.1
            }
            .alert("Book", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) { Button("OK") { error = nil } } message: { Text(error ?? "") }
    }
    private var portableBookJSON: String {
        var value: [String: Any] = ["sourceId": book.sourceID, "id": book.bookID, "title": book.title,
            "author": book.author, "description": book.summary, "tags": book.tags,
            "durationMs": Int64(min(max(0, book.durationSeconds.isFinite ? book.durationSeconds * 1000 : 0), 9e15)), "sizeBytes": book.sizeBytes]
        value["coverUrl"] = book.coverURL; value["series"] = book.series; value["narrator"] = book.narrator
        value["releaseDate"] = book.releaseDate; value["priceLabel"] = book.price; value["availabilityLabel"] = book.availability
        guard let data = try? JSONSerialization.data(withJSONObject: value, options: [.sortedKeys]) else { return "{}" }
        return String(data: data, encoding: .utf8) ?? "{}"
    }
    private func feedback(_ value: String, label: String, icon: String) -> some View {
        Button {
            do {
                if verdict == value { try store.clearFeedback(workKey: book.workKey) }
                else { try store.setFeedback(workKey: book.workKey, bookJSON: portableBookJSON, verdict: value) }
                revision += 1
            } catch { self.error = error.localizedDescription }
        } label: {
            Label(label, systemImage: icon + (verdict == value ? ".fill" : "")).labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
        }.accessibilityValue(verdict == value ? "Selected" : "Not Selected")
    }
}

struct CompactBookSummary: View {
    let text: String
    @State private var expanded = false
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(RecordingSummary.readable(text)).lineLimit(expanded ? nil : 3).textSelection(.enabled)
            Button(expanded ? "Read less" : "Read more") { expanded.toggle() }.font(ListenerTypography.sans(14))
        }
    }
}
