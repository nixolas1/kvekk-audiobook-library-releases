import SwiftUI

struct CompactPlayerView: View {
    @Bindable var player: PlaybackService
    @Bindable var store: LibraryStore
    @Binding var showPlayer: Bool
    @Environment(\.userCovers) private var userCovers
    @Environment(\.playerOutputControls) private var outputControls
    private var localCoverID: String? { book.flatMap { userCovers?.coverURL(bookID: $0.id)?.lastPathComponent } }
    private var book: LibraryBook? { store.books.first { $0.id == player.currentBookID } }
    private var metadataKey: String { [player.currentBookID ?? "", book?.author ?? "", book?.coverURL ?? "", localCoverID ?? ""].joined(separator: "|") }
    private var remaining: String {
        PlayerTimePresentation.text(.bookRemaining, elapsed: 0, duration: nil, bookElapsed: player.bookPositionSeconds,
            bookDuration: player.bookDurationSeconds, rate: Double(player.effectiveRate), listeningTime: player.preferences.adjustTimeForRate)
    }
    var body: some View {
        HStack(spacing: 8) {
            metadata
            controls
        }
        .padding(.horizontal, 12)
        .frame(height: 44)
        .accessibilityIdentifier("compact-player")
        .background {
            if let outputControls {
                PlayerOutputControlPreparation(controls: outputControls, isPlayerVisible: { showPlayer })
                    .frame(width: 0, height: 0).accessibilityHidden(true).allowsHitTesting(false)
            }
        }
        .task(id: metadataKey) {
            if let book { let covers = userCovers, bookID = book.id
                player.updateNowPlayingMetadata(bookID: bookID, author: book.author, coverURL: book.coverURL,
                    localCoverID: localCoverID, loadLocalCover: { await covers?.image(bookID: bookID) }) }
        }
    }
    private var metadata: some View {
        Button { showPlayer = true } label: {
            HStack(spacing: 8) {
                if let book { BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID, bookID: book.id).frame(width: 32, height: 40).accessibilityHidden(true) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(player.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Text(remaining).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }.frame(maxWidth: .infinity, alignment: .leading)
            }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain)
            .simultaneousGesture(DragGesture(minimumDistance: 16).onEnded { gesture in
                if gesture.translation.height < -35 && abs(gesture.translation.height) > abs(gesture.translation.width) * 1.5 {
                    showPlayer = true
                }
            })
            .accessibilityLabel("Open Now Playing, \(player.title)").accessibilityValue(player.errorMessage.map { _ in remaining + ". Playback needs attention." } ?? remaining)
            .accessibilityHint(player.errorMessage == nil ? "Opens playback controls." : "Open Now Playing to review the playback error.")
    }
    private var controls: some View {
        HStack(spacing: 0) {
            PlayerIntervalButton(seconds: player.preferences.backwardSeconds, back: true, size: 44) { player.skip(seconds: -Double(player.preferences.backwardSeconds)) }
            Button {
                player.isPlaying ? player.pause() : player.play()
            } label: {
                Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                    .font(.title2).frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(player.isPlaying ? "Pause" : "Play")
        }.fixedSize(horizontal: true, vertical: false)
    }
}
