import SwiftUI
import QuartzCore
import UIKit

/// The mini row, sheet, artwork and system tab bar all read the same expansion.
/// Positions are in points in a stationary coordinate space, even during a drag.
struct PlayerSheetMotion {
    static let settlingDuration: TimeInterval = 0.3
    private static let ease = UnitCurve.bezier(
        startControlPoint: UnitPoint(x: 0, y: 0), endControlPoint: UnitPoint(x: 0.2, y: 1)
    )

    private(set) var expansion: CGFloat = 0
    private(set) var dragOrigin: CGFloat?
    private(set) var destination: CGFloat?
    private var startedAt: TimeInterval = 0
    private var start: CGFloat = 0

    var isMoving: Bool { dragOrigin != nil || destination != nil }
    var presented: Bool { expansion > 0 || destination == 1 || (dragOrigin ?? 0) > 0 }
    var acceptsControls: Bool { expansion >= 0.95 && dragOrigin == nil && destination != 0 }
    var controlsOpacity: Double { min(1, max(0, (Double(expansion) - 0.78) / 0.22)) }
    var artworkExpansion: CGFloat { Self.eased(expansion) }

    /// Only these boundaries affect the tab hierarchy or the actual Player.
    /// Finger and display-link frames belong to the moving layers alone.
    struct Phase: Equatable {
        let presented: Bool
        let moving: Bool
        let dragging: Bool
        let fromMini: Bool
        let showFullCover: Bool
        let acceptsControls: Bool
    }
    var phase: Phase {
        Phase(presented: presented, moving: isMoving, dragging: dragOrigin != nil,
              fromMini: dragOrigin == 0, showFullCover: expansion == 1, acceptsControls: acceptsControls)
    }

    private static func eased(_ fraction: CGFloat) -> CGFloat {
        CGFloat(ease.value(at: Double(min(1, max(0, fraction)))))
    }

    func compactOpacity(travel: CGFloat, gap: CGFloat) -> Double {
        Double(max(0, 1 - artworkExpansion * max(0, travel) / max(1, gap)))
    }

    /// Grow and center the cover early. Its top edge still tracks the finger linearly.
    func coverFrame(from mini: CGRect, to full: CGRect) -> CGRect {
        let growth = artworkExpansion
        return CGRect(x: mini.minX + (full.minX - mini.minX) * growth,
                      y: mini.minY + (full.minY - mini.minY) * expansion,
                      width: mini.width + (full.width - mini.width) * growth,
                      height: mini.height + (full.height - mini.height) * growth)
    }

    func surfaceFrame(from mini: CGRect, in size: CGSize) -> CGRect {
        let growth = artworkExpansion
        return CGRect(x: mini.minX * (1 - growth), y: mini.minY * (1 - expansion),
                      width: mini.width + (size.width - mini.width) * growth,
                      height: mini.height + (size.height - mini.height) * expansion)
    }

    static func canStart(translation: CGSize, expansion: CGFloat, atTop: Bool) -> Bool {
        guard abs(translation.height) > abs(translation.width) else { return false }
        if expansion == 0 { return translation.height < 0 }
        if expansion == 1 { return atTop && translation.height > 0 }
        return true
    }

    mutating func drag(translation: CGFloat, travel: CGFloat, reduceMotion: Bool) {
        if dragOrigin == nil { dragOrigin = expansion }
        destination = nil
        // Reduce Motion still recognizes a swipe. Commit it on release without
        // moving the cover or the listener's place in the underlying tab.
        guard !reduceMotion, let dragOrigin else { return }
        expansion = min(1, max(0, dragOrigin - translation / max(1, travel)))
    }

    func shouldOpen(translation: CGFloat, travel: CGFloat, velocity: CGFloat) -> Bool {
        let origin = dragOrigin ?? expansion
        let delta = -translation / max(1, travel)
        let flick = abs(delta) > 0.035 && abs(velocity) > 1_100
        if origin == 0 { return delta > 0.22 || (delta > 0.035 && velocity < -1_100) }
        if origin == 1 { return !(delta < -0.22 || (delta < -0.035 && velocity > 1_100)) }
        // A drag can interrupt a settle in either direction.
        if flick { return velocity < 0 }
        if abs(delta) > 0.22 { return delta > 0 }
        return origin + delta >= 0.5
    }

    mutating func settle(open: Bool, now: TimeInterval, animated: Bool) {
        let target: CGFloat = open ? 1 : 0
        if animated && destination == target { return }
        dragOrigin = nil
        guard animated, expansion != target else {
            destination = nil
            expansion = target
            return
        }
        start = expansion
        startedAt = now
        destination = target
    }

    mutating func advance(to timestamp: TimeInterval) {
        guard let destination else { return }
        let elapsed = max(0, timestamp - startedAt)
        if elapsed >= Self.settlingDuration {
            expansion = destination
            self.destination = nil
        } else {
            expansion = start + (destination - start) * Self.eased(CGFloat(elapsed / Self.settlingDuration))
        }
    }
}

/// A display link exists only for an active settle. The model holds the exact
/// last drawn fraction, so reversing a gesture never jumps to a logical endpoint.
@MainActor @Observable final class PlayerSheetController: NSObject {
    nonisolated static let coverSpace = "NowPlayingCover"
    nonisolated static let miniSpace = "NowPlayingAccessory"
    private(set) var phase = PlayerSheetMotion().phase
    private(set) var motion = PlayerSheetMotion() {
        didSet {
            let next = motion.phase
            if phase != next { phase = next }
        }
    }
    var miniFrame = CGRect.zero
    var miniCoverSlot = CGRect.zero
    var fullCover = CGRect.zero
    var atTop = true
    @ObservationIgnored private var link: CADisplayLink?
    @ObservationIgnored private var dragOwner: UUID?

    var travel: CGFloat { max(1, miniFrame.minY) }

    func beginDrag(owner: UUID, translation: CGFloat, reduceMotion: Bool) {
        guard dragOwner == nil else { return }
        dragOwner = owner
        stopLink()
        motion.drag(translation: translation, travel: travel, reduceMotion: reduceMotion)
    }

    func updateDrag(owner: UUID, translation: CGFloat, reduceMotion: Bool) {
        guard dragOwner == owner else { return }
        motion.drag(translation: translation, travel: travel, reduceMotion: reduceMotion)
    }

    func endDrag(owner: UUID, translation: CGFloat, velocity: CGFloat, animated: Bool) -> Bool? {
        guard dragOwner == owner else { return nil }
        let open = motion.shouldOpen(translation: translation, travel: travel, velocity: velocity)
        settle(open: open, animated: animated)
        return open
    }

    func cancelDrag(owner: UUID, open: Bool, animated: Bool) {
        guard dragOwner == owner else { return }
        settle(open: open, animated: animated)
    }

    func settle(open: Bool, animated: Bool) {
        dragOwner = nil
        motion.settle(open: open, now: CACurrentMediaTime(), animated: animated)
        guard motion.destination != nil else { stopLink(); return }
        guard link == nil else { return }
        let displayLink = CADisplayLink(target: self, selector: #selector(advance(_:)))
        link = displayLink
        displayLink.add(to: .main, forMode: .common)
    }

    @objc private func advance(_ sender: CADisplayLink) {
        motion.advance(to: sender.targetTimestamp)
        if motion.destination == nil { stopLink() }
    }

    private func stopLink() {
        link?.invalidate()
        link = nil
    }
}

/// The tab accessory and the overlay are hosted by different controllers.
/// Keep one pan on their shared window from touch-down through release.
/// It is eligible only inside the visible mini player or the expanded sheet.
struct PlayerSheetPan: UIViewRepresentable {
    let sheet: PlayerSheetController
    let enabled: Bool
    let reduceMotion: Bool
    @Binding var showPlayer: Bool

    func makeUIView(context: Context) -> Anchor { Anchor() }

    func updateUIView(_ view: Anchor, context: Context) {
        view.sheet = sheet
        view.enabled = enabled
        view.reduceMotion = reduceMotion
        view.destination = $showPlayer
    }

    static func dismantleUIView(_ view: Anchor, coordinator: ()) { view.detach() }

    final class Anchor: UIView, UIGestureRecognizerDelegate {
        weak var sheet: PlayerSheetController?
        var destination: Binding<Bool>?
        var enabled = false
        var reduceMotion = false
        private let owner = UUID()
        private lazy var pan: UIPanGestureRecognizer = {
            let recognizer = UIPanGestureRecognizer(target: self, action: #selector(handle(_:)))
            recognizer.maximumNumberOfTouches = 1
            recognizer.delegate = self
            return recognizer
        }()

        override func didMoveToWindow() {
            super.didMoveToWindow()
            guard window !== pan.view else { return }
            detach()
            window?.addGestureRecognizer(pan)
        }

        func detach() {
            sheet?.cancelDrag(owner: owner, open: destination?.wrappedValue ?? false, animated: false)
            pan.view?.removeGestureRecognizer(pan)
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            guard enabled, let sheet, !sheet.phase.dragging, let window,
                  let root = window.rootViewController, root.presentedViewController == nil,
                  let content = root.viewIfLoaded, let target = touch.view, target.isDescendant(of: content) else { return false }
            return sheet.phase.presented || sheet.miniFrame.contains(touch.location(in: window))
        }

        override func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard enabled, let sheet, !sheet.phase.dragging else { return false }
            let translation = pan.translation(in: window)
            let direction = translation == .zero ? pan.velocity(in: window) : translation
            return PlayerSheetMotion.canStart(translation: CGSize(width: direction.x, height: direction.y),
                                              expansion: sheet.motion.expansion, atTop: sheet.atTop)
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer) -> Bool {
            true
        }

        @objc private func handle(_ pan: UIPanGestureRecognizer) {
            guard let sheet, let destination else { return }
            let translation = pan.translation(in: window).y
            switch pan.state {
            case .began:
                guard enabled else { return }
                sheet.beginDrag(owner: owner, translation: translation, reduceMotion: reduceMotion)
            case .changed:
                sheet.updateDrag(owner: owner, translation: translation, reduceMotion: reduceMotion)
            case .ended:
                if let open = sheet.endDrag(owner: owner, translation: translation, velocity: pan.velocity(in: window).y,
                                            animated: !reduceMotion) { destination.wrappedValue = open }
            case .cancelled, .failed:
                sheet.cancelDrag(owner: owner, open: destination.wrappedValue, animated: !reduceMotion)
            default: break
            }
        }
    }
}
