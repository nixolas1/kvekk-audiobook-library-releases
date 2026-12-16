import SwiftUI

struct DiscoveryReadNotice: Identifiable {
    let undo: RatingUndo
    let message: String
    let expiresAt: ContinuousClock.Instant
    var id: UUID { undo.event }

    init(_ undo: RatingUndo, message: String = "Marked read", now: ContinuousClock.Instant = .now) {
        self.undo = undo
        self.message = message
        expiresAt = now.advanced(by: .seconds(3))
    }

    func expires(event: UUID, at time: ContinuousClock.Instant) -> Bool {
        id == event && time >= expiresAt
    }
}

extension View {
    /// The parent owns this overlay so removing a newly read row cannot remove its Undo action.
    func discoveryReadNotice(_ notice: Binding<DiscoveryReadNotice?>, store: LibraryStore,
                             onUndo: @escaping (RatingUndo) -> Void = { _ in }) -> some View {
        overlay(alignment: .bottom) {
            if let current = notice.wrappedValue {
                HStack(spacing: 12) {
                    Text(current.message).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
                    Button("Undo") {
                        do {
                            try store.undoDiscoveryMutation(current.undo)
                            onUndo(current.undo)
                            notice.wrappedValue = nil
                        } catch { store.errorMessage = error.localizedDescription }
                    }.frame(minWidth: 44, minHeight: 44)
                    Button("Done") { notice.wrappedValue = nil }.frame(minWidth: 44, minHeight: 44)
                }
                .buttonStyle(.borderless)
                .padding(.horizontal, 16).padding(.vertical, 4)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
                .padding(.horizontal, 16).padding(.bottom, 8)
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("discovery-read-notice")
                .task(id: current.id) {
                    do { try await ContinuousClock().sleep(until: current.expiresAt) } catch { return }
                    if notice.wrappedValue?.expires(event: current.id, at: .now) == true {
                        notice.wrappedValue = nil
                    }
                }
            }
        }
    }
}

struct DiscoveryRecommendationActions: View {
    let book: SourceBook
    var markRead: (() -> Void)?
    var markSeries: (() -> Void)?
    let archive: () -> Void
    let dislike: () -> Void
    var finishedWording = false

    var body: some View {
        if let markRead { Button(finishedWording ? "Mark finished" : "Mark as read", systemImage: "checkmark.circle", action: markRead) }
        if let markSeries, !LibraryPresentation.seriesKey(book).isEmpty {
            Button(finishedWording ? "Mark series finished…" : "Mark series as read…", systemImage: "checkmark.circle.fill", action: markSeries)
                .accessibilityIdentifier("series-mark-read")
        }
        Section {
            Button("Archive recommendation", systemImage: "archivebox", action: archive)
                .accessibilityHint("Hides this suggestion without changing your taste or read status.")
            Button("Recommend less like this", systemImage: "hand.thumbsdown", action: dislike)
                .accessibilityHint("Changes suggestions without marking this book read.")
        }
    }
}

struct DiscoveryLanguageReveal: View {
    let count: Int
    @Binding var reveal: Bool
    var body: some View {
        if count > 0 {
            Button {
                reveal.toggle()
            } label: {
                Label(reveal ? "Apply language filter" : "Show \(count) hidden by language", systemImage: "globe")
                    .font(.subheadline).frame(minHeight: 44)
            }.buttonStyle(.borderless)
        }
    }
}
