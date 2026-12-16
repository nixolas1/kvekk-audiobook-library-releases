import SwiftUI
import UIKit

/// Keeps the original tab stacks alive. A sheet presentation transition cannot
/// accept a partially opened drag from a different hosting controller.
struct PlayerSheetPresenter: ViewModifier {
    let player: PlaybackService
    let store: LibraryStore
    @Binding var showPlayer: Bool
    var interactionAllowed = true
    @Environment(\.userCovers) private var userCovers
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var sheet = PlayerSheetController()
    @State private var loaded: LoadedCover?
    @State private var frozen: LoadedCover?

    private struct LoadedCover {
        let source: PlayerArtworkSource
        let artwork: PlayerSheetArtwork
    }

    private func source(for book: LibraryBook?) -> PlayerArtworkSource? {
        guard let id = player.currentBookID else { return nil }
        return PlayerArtworkSource(bookID: id, remote: book?.coverURL,
                                   localID: userCovers?.coverURL(bookID: id)?.lastPathComponent)
    }

    func body(content: Content) -> some View {
        let book = store.books.first { $0.id == player.currentBookID }
        let source = self.source(for: book)
        let current = loaded?.source == source ? loaded?.artwork ?? PlayerSheetArtwork() : PlayerSheetArtwork()
        let artwork = frozen?.source.bookID == source?.bookID ? frozen?.artwork ?? current : current
        let presented = sheet.phase.presented
        tabs(content, artwork: artwork)
            .accessibilityHidden(presented)
            .allowsHitTesting(!presented || sheet.phase.fromMini)
            .overlay {
                if presented {
                    PlayerSheetStage(player: player, store: store, artwork: artwork, sheet: sheet, showPlayer: $showPlayer)
                        .transition(.identity)
                }
            }
            .background {
                PlayerSheetPan(sheet: sheet, enabled: interactionAllowed && scenePhase == .active && player.currentBookID != nil,
                               reduceMotion: reduceMotion, showPlayer: $showPlayer)
                    .allowsHitTesting(false).accessibilityHidden(true)
            }
            .environment(\.listenerPlayerArtwork, artwork)
            .task(id: [source?.bookID, book?.author, source?.remote, source?.localID]) {
                guard let source, let book else { return }
                let covers = userCovers
                player.updateNowPlayingMetadata(bookID: source.bookID, author: book.author, coverURL: source.remote,
                    localCoverID: source.localID, loadLocalCover: { await covers?.image(bookID: source.bookID) })
            }
            .task(id: source) {
                guard let source else { loaded = nil; return }
                let image = await source.load(covers: userCovers)
                guard !Task.isCancelled else { return }
                loaded = LoadedCover(source: source, artwork: image)
            }
            .onChange(of: sheet.phase.moving) { _, moving in
                frozen = moving ? source.map { LoadedCover(source: $0, artwork: current) } : nil
            }
            .onChange(of: showPlayer, initial: true) { _, open in
                if open {
                    UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
                }
                sheet.settle(open: open, animated: animate)
            }
            .onChange(of: player.currentBookID) { _, id in
                if id == nil {
                    showPlayer = false
                    sheet.settle(open: false, animated: false)
                    sheet.miniFrame = .zero
                    sheet.miniCoverSlot = .zero
                }
            }
            .onChange(of: presented) { _, visible in
                player.playerPresentationChanged(visible)
                if !visible {
                    sheet.fullCover = .zero
                    sheet.atTop = true
                }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase != .active { sheet.settle(open: showPlayer, animated: false) }
            }
            .onChange(of: reduceMotion) { _, reduced in
                if reduced { sheet.settle(open: showPlayer, animated: false) }
            }
            .onDisappear { sheet.settle(open: showPlayer, animated: false) }
    }

    private var animate: Bool {
        !reduceMotion && scenePhase == .active && !sheet.miniFrame.isEmpty && !sheet.miniCoverSlot.isEmpty
    }

    @ViewBuilder private func tabs(_ content: Content, artwork: PlayerSheetArtwork) -> some View {
        if #available(iOS 26.1, *) {
            content.tabViewBottomAccessory(isEnabled: player.currentBookID != nil) {
                CompactPlayerView(player: player, artwork: artwork, sheet: sheet, showPlayer: $showPlayer)
            }
        } else if player.currentBookID != nil {
            content.tabViewBottomAccessory {
                CompactPlayerView(player: player, artwork: artwork, sheet: sheet, showPlayer: $showPlayer)
            }
        } else { content }
    }
}

/// The player moves with the sheet, but the artwork interpolates between two
/// stationary endpoints. Keep both endpoints in the stage's local coordinates.
struct PlayerSheetPlacement: Equatable, Sendable {
    let origin: CGPoint
    let offsetY: CGFloat

    init(bounds: CGRect, mini: CGRect, expansion: CGFloat) {
        origin = bounds.origin
        offsetY = (mini.minY - bounds.minY) * (1 - expansion)
    }

    func coverDestination(for displayedFrame: CGRect) -> CGRect {
        displayedFrame.offsetBy(dx: -origin.x, dy: -origin.y - offsetY)
    }
}

private struct PlayerSheetPlacementKey: EnvironmentKey {
    static let defaultValue: PlayerSheetPlacement? = nil
}

private extension EnvironmentValues {
    var playerSheetPlacement: PlayerSheetPlacement? {
        get { self[PlayerSheetPlacementKey.self] }
        set { self[PlayerSheetPlacementKey.self] = newValue }
    }
}

/// NavigationStack can resolve a named coordinate space outside its host
/// as global. Use the actual window frame and the same offset as the player.
struct PlayerSheetCoverMeasurement: ViewModifier {
    let sheet: PlayerSheetController?
    @Environment(\.playerSheetPlacement) private var placement

    func body(content: Content) -> some View {
        let placement = self.placement
        content.onGeometryChange(for: CGRect.self) { geometry in
            placement?.coverDestination(for: geometry.frame(in: .global)) ?? .zero
        } action: { frame in
            if let sheet, !frame.isEmpty, sheet.fullCover != frame {
                sheet.fullCover = frame
            }
        }
    }
}

private struct PlayerSheetStage: View {
    let player: PlaybackService
    let store: LibraryStore
    let artwork: PlayerSheetArtwork
    let sheet: PlayerSheetController
    @Binding var showPlayer: Bool

    var body: some View {
        GeometryReader { viewport in
            let bounds = viewport.frame(in: .global)
            let motion = sheet.motion
            let placement = PlayerSheetPlacement(bounds: bounds, mini: sheet.miniFrame, expansion: motion.expansion)
            ZStack(alignment: .topLeading) {
                // Block tab content while the window's pan follows the original touch.
                Color.clear.contentShape(Rectangle())
                PlayerView(player: player, store: store, onClose: { showPlayer = false }, sheet: sheet)
                    .environment(\.playerSheetPlacement, placement)
                    .opacity(motion.controlsOpacity)
                    .offset(y: placement.offsetY)
                    .allowsHitTesting(motion.acceptsControls)
                    .accessibilityHidden(!motion.acceptsControls)
                    .accessibilityAddTraits(.isModal)
                if motion.expansion < 1 {
                    ZStack(alignment: .topLeading) { movingArtwork(at: placement) }
                        .frame(width: bounds.width, height: bounds.height, alignment: .topLeading)
                        .mask { surface { Color.white } }
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
            .frame(width: viewport.size.width, height: viewport.size.height, alignment: .topLeading)
            .background {
                surface { PlayerSheetBackground(expansion: motion.expansion, tint: artwork.tint) }
            }
            .contentShape(Rectangle())
        }
    }

    /// A tall cover grows faster than the sheet at the beginning of a swipe.
    /// Use the same clipping edge for the moving artwork and the opaque fill.
    private func surface<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        let face = content()
        return GeometryReader { screen in
            let frame = screen.frame(in: .global)
            let mini = sheet.miniFrame.offsetBy(dx: -frame.minX, dy: -frame.minY)
            let surface = sheet.motion.surfaceFrame(from: mini, in: frame.size)
            face.frame(width: surface.width, height: surface.height)
                .clipShape(RoundedRectangle(cornerRadius: mini.height * 0.5 * (1 - sheet.motion.artworkExpansion)))
                .offset(x: surface.minX, y: surface.minY)
        }.ignoresSafeArea(.container)
    }

    @ViewBuilder private func movingArtwork(at placement: PlayerSheetPlacement) -> some View {
        let motion = sheet.motion
        let slot = sheet.miniCoverSlot.offsetBy(dx: sheet.miniFrame.minX - placement.origin.x,
                                               dy: sheet.miniFrame.minY - placement.origin.y)
        let mini = artwork.fitted(in: slot)
        let full = sheet.fullCover.isEmpty ? mini : sheet.fullCover
        let frame = motion.coverFrame(from: mini, to: full)
        let labelOpacity = motion.compactOpacity(travel: abs(full.maxX - mini.maxX), gap: 8)
        if labelOpacity > 0 {
            CompactPlayerRow(player: player, artwork: artwork)
                .frame(width: sheet.miniFrame.width)
                .offset(x: sheet.miniFrame.minX - placement.origin.x, y: placement.offsetY)
                .opacity(labelOpacity)
        }
        if !frame.isEmpty {
            PlayerCoverFace(artwork: artwork, title: player.title, size: frame.size, expansion: motion.artworkExpansion,
                            progress: player.coverProgress, progressOpacity: motion.controlsOpacity)
                .position(x: frame.midX, y: frame.midY)
        }
    }
}

/// Translate only the native bar, never the Library or its navigation stack.
/// Do not replace the system search tab, take snapshots or duplicate tab items.
struct PlayerTabBarMovement: UIViewRepresentable {
    let expansion: CGFloat

    func makeUIView(context: Context) -> BarAnchor { BarAnchor() }
    func updateUIView(_ view: BarAnchor, context: Context) { view.move(to: expansion) }
    static func dismantleUIView(_ view: BarAnchor, coordinator: ()) { view.move(to: 0) }

    final class BarAnchor: UIView {
        private weak var bar: UITabBar?
        private var original: CGAffineTransform?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            guard window != nil else { move(to: 0); bar = nil; return }
            var responder: UIResponder? = self
            while let current = responder {
                if let controller = current as? UITabBarController { bar = controller.tabBar; break }
                if let controller = (current as? UIViewController)?.tabBarController { bar = controller.tabBar; break }
                responder = current.next
            }
        }

        func move(to expansion: CGFloat) {
            guard let bar else { return }
            if expansion == 0 {
                if let original { bar.transform = original; self.original = nil }
                return
            }
            if original == nil { original = bar.transform }
            let travel = bar.bounds.height
            bar.transform = (original ?? .identity).translatedBy(x: 0, y: travel * expansion)
        }
    }
}
