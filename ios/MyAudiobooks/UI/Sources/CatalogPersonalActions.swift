import SwiftUI

/// Interested is a reversible shortlist. Taste controls above it do not
/// complete a book. Only an explicit read action can create a read-only mark.
struct CatalogPersonalActions: View {
    let book: SourceBook
    let saved: LibraryBook?
    let store: LibraryStore
    @Binding var notice: DiscoveryReadNotice?
    @Environment(PlaybackService.self) private var player
    @Environment(\.audiobookshelfProgress) private var progress
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var rating = false
    @State private var error: String?

    private var interested: Bool {
        _ = store.stateRevision
        return store.isInterested(book)
    }

    var body: some View {
        let selected = interested
        let finished = saved.map { store.libraryFinished($0) } == true
        VStack(spacing: 4) {
            let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 16))
            layout {
                Button {
                    do { try store.toggleInterested(book) }
                    catch { self.error = error.localizedDescription }
                } label: {
                    Label("Interested", systemImage: selected ? "bookmark.fill" : "bookmark")
                        .frame(minHeight: 44)
                }
                .accessibilityLabel(selected ? "Remove from Interested" : "Mark interested")
                .accessibilityValue(selected ? "Interested" : "Not interested")
                Button("Finish and rate…") { rating = true }
                    .frame(minHeight: 44)
                    .confirmationDialog("Finish and rate", isPresented: $rating, titleVisibility: .visible) {
                        Button("Liked") { update(finished: true, verdict: "liked") }
                        Button("Disliked") { update(finished: true, verdict: "disliked") }
                        Button("Cancel", role: .cancel) {}
                    } message: { Text(book.title) }
            }
            Button { update(finished: !finished) } label: {
                Label(finished ? "Mark as not finished" : "Mark finished",
                      systemImage: finished ? "checkmark.circle.fill" : "checkmark.circle")
                    .frame(minHeight: 44)
            }.accessibilityValue(finished ? "Finished" : "Not finished")
            if let error { Text(error).font(.footnote).foregroundStyle(.red) }
        }.font(.subheadline).frame(maxWidth: .infinity)
    }

    private func update(finished: Bool, verdict: String? = nil) {
        do {
            error = nil
            if finished, let saved, let playing = player.currentBookID,
               playing == saved.id || playing == store.listAliases[saved.id] { player.pause() }
            let undo: RatingUndo
            if let verdict {
                undo = try store.rateFinishedBook(book, verdict: verdict, explicitCompletion: true, savedID: saved?.id)
            } else {
                undo = try store.setCatalogReadWithUndo(book, finished: finished, savedID: saved?.id)
            }
            Self.reportChanges(undo, store: store, progress: progress)
            let message = verdict != nil ? "Rated as finished" : (finished ? "Marked finished" : "Marked as not finished")
            notice = DiscoveryReadNotice(undo, message: message)
        } catch { self.error = error.localizedDescription }
    }

    static func reportChanges(_ undo: RatingUndo, store: LibraryStore, progress: AudiobookshelfProgressOutbox?) {
        guard let progress else { return }
        for change in undo.changes {
            guard let snapshot = change.before, let current = store.books.first(where: { $0.id == snapshot.id }),
                  current.addedAt == snapshot.addedAt else { continue }
            progress.record(bookID: current.id, trackIndex: current.trackIndex,
                            positionSeconds: current.positionSeconds, confirmedSeconds: 0, finished: current.finished)
        }
    }
}
