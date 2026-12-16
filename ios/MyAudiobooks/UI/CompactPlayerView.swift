import SwiftUI

struct CompactPlayerView: View {
    let player: PlaybackService
    let artwork: PlayerSheetArtwork
    let sheet: PlayerSheetController
    @Binding var showPlayer: Bool
    @Environment(\.listenerPalette) private var palette
    @Environment(\.playerOutputControls) private var outputControls

    var body: some View {
        // Keep the measured accessory slot stable while the artwork travels.
        ZStack {
            Color.clear
            CompactPlayerRow(player: player, artwork: artwork, sheet: sheet, expand: { showPlayer = true })
                .foregroundStyle(palette.onSurface, palette.onSurfaceVariant)
                .background(palette.compactPlayerFill, in: Capsule())
                .opacity(sheet.phase.presented ? 0 : 1)
        }
            .frame(height: 44)
            .coordinateSpace(name: PlayerSheetController.miniSpace)
            .contentShape(Rectangle())
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("compact-player")
            .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { frame in
                // A rotation can change the destination while Now Playing is open.
                // Ignore the tab bar's own vertical translation during the gesture.
                if !frame.isEmpty && (!sheet.phase.presented || abs(frame.width - sheet.miniFrame.width) > 1) {
                    sheet.miniFrame = frame
                }
            }
            .accessibilityHidden(sheet.phase.presented)
            .background {
                PlayerTabBarMovement(expansion: sheet.motion.expansion)
                    .frame(width: 0, height: 0).accessibilityHidden(true).allowsHitTesting(false)
                if let outputControls {
                    PlayerOutputControlPreparation(controls: outputControls, isPlayerVisible: { showPlayer })
                        .frame(width: 0, height: 0).accessibilityHidden(true).allowsHitTesting(false)
                }
            }
    }
}

/// The short-lived moving label uses this same layout with an empty artwork
/// slot. Only the stationary accessory owns actions and accessibility.
struct CompactPlayerRow: View {
    @Environment(\.listenerPalette) private var palette
    let player: PlaybackService
    let artwork: PlayerSheetArtwork
    var sheet: PlayerSheetController?
    var expand: () -> Void = {}
    @AccessibilityFocusState private var focused: Bool
    private var acceptsTap: Bool { sheet?.phase.presented == false && sheet?.phase.moving == false }

    private var remaining: String {
        PlayerTimePresentation.text(.bookRemaining, elapsed: 0, duration: nil, bookElapsed: player.bookPositionSeconds,
            bookDuration: player.bookDurationSeconds, rate: Double(player.effectiveRate), listeningTime: player.preferences.adjustTimeForRate)
    }

    var body: some View {
        HStack(spacing: 8) {
            if let sheet, sheet.phase.presented && !sheet.phase.fromMini {
                // The tab accessory has a separate accessibility host. Even a
                // hidden row can otherwise expose a second set of controls.
                Color.clear.accessibilityHidden(true)
            } else {
                metadata
                controls
            }
        }
        .padding(.horizontal, 12)
        .frame(height: 44)
        .onChange(of: sheet?.phase.presented) { wasPresented, presented in
            if wasPresented == true && presented == false { focused = true }
        }
    }

    private var metadata: some View {
        Button { if acceptsTap { expand() } } label: {
            HStack(spacing: 8) {
                let size = artwork.fitted(width: 32, height: 40)
                Color.clear.frame(width: 32, height: 40)
                    .overlay {
                        if let sheet, !sheet.phase.presented {
                            PlayerCoverFace(artwork: artwork, title: player.title, size: size, expansion: 0)
                        }
                    }
                    .onGeometryChange(for: CGRect.self) { geometry in
                        geometry.frame(in: .named(PlayerSheetController.miniSpace))
                    } action: { frame in
                        if let sheet, !frame.isEmpty { sheet.miniCoverSlot = frame }
                    }
                VStack(alignment: .leading, spacing: 2) {
                    Text(player.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Text(remaining).font(.caption).foregroundStyle(palette.onSurfaceVariant).lineLimit(1)
                }.frame(maxWidth: .infinity, alignment: .leading)
            }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain)
            .accessibilityLabel("Open Now Playing, \(player.title)").accessibilityValue(player.errorMessage.map { _ in remaining + ". Playback needs attention." } ?? remaining)
            .accessibilityHint(player.errorMessage == nil ? "Opens playback controls." : "Open Now Playing to review the playback error.")
            .accessibilityIdentifier("player-expand")
            .accessibilityFocused($focused)
    }

    private var controls: some View {
        HStack(spacing: 0) {
            PlayerIntervalButton(seconds: player.preferences.backwardSeconds, back: true, size: 44) {
                if acceptsTap { player.skip(seconds: -Double(player.preferences.backwardSeconds)) }
            }
            Button {
                guard acceptsTap else { return }
                player.togglePlayback()
            } label: {
                Image(systemName: player.playbackRequested ? "pause.fill" : "play.fill")
                    .font(.title2).frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(player.playbackRequested ? "Pause" : "Play")
        }.fixedSize(horizontal: true, vertical: false)
    }
}
