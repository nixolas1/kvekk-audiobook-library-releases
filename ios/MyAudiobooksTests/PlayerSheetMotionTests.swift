import SwiftUI
import UIKit
import XCTest
@testable import MyAudiobooks

final class PlayerSheetMotionTests: XCTestCase {
    func testSwipeThresholdsAreSymmetricAndRejectTinyFlicks() {
        var motion = PlayerSheetMotion()
        func opens(_ distance: CGFloat, velocity: CGFloat = 0) -> Bool {
            motion.shouldOpen(translation: distance, travel: 1_000, velocity: velocity)
        }
        XCTAssertFalse(opens(-220))
        XCTAssertTrue(opens(-221))
        XCTAssertFalse(opens(-35, velocity: -2_000))
        XCTAssertFalse(opens(-36, velocity: -1_100))
        XCTAssertTrue(opens(-36, velocity: -1_101))
        XCTAssertFalse(opens(100, velocity: -2_000))
        motion.settle(open: true, now: 0, animated: false)
        XCTAssertTrue(opens(220))
        XCTAssertFalse(opens(221))
        XCTAssertTrue(opens(35, velocity: 2_000))
        XCTAssertFalse(opens(36, velocity: 1_101))
        XCTAssertTrue(opens(-100, velocity: 2_000))
    }

    func testVerticalDragEligibilityRespectsScrollPositionAndManualSeeking() {
        func accepts(x: CGFloat = 0, y: CGFloat, expansion: CGFloat, atTop: Bool = true) -> Bool {
            PlayerSheetMotion.canStart(translation: CGSize(width: x, height: y),
                                       expansion: expansion, atTop: atTop)
        }
        XCTAssertFalse(accepts(x: 100, y: -5, expansion: 0))
        XCTAssertFalse(accepts(y: 20, expansion: 0))
        XCTAssertTrue(accepts(y: -20, expansion: 0))
        XCTAssertFalse(accepts(y: -20, expansion: 1))
        XCTAssertFalse(accepts(y: 20, expansion: 1, atTop: false))
        XCTAssertTrue(accepts(y: 20, expansion: 1))
        XCTAssertTrue(accepts(y: -20, expansion: 0.7))
        XCTAssertTrue(accepts(y: 20, expansion: 0.7))
    }

    func testArtworkGrowsBeforeControlsAndTracksTheFingerVertically() {
        let mini = CGRect(x: 20, y: 700, width: 30, height: 40)
        let full = CGRect(x: 95, y: 140, width: 180, height: 240)
        var motion = PlayerSheetMotion()
        XCTAssertEqual(motion.coverFrame(from: mini, to: full), mini)
        XCTAssertEqual(motion.compactOpacity(travel: 225, gap: 8), 1)
        motion.drag(translation: -350, travel: 700, reduceMotion: false)
        let frame = motion.coverFrame(from: mini, to: full)
        XCTAssertEqual(frame.minY, 420, accuracy: 0.001)
        // Cubic Bézier (0, 0, 0.2, 1), independent of the settle's timing.
        XCTAssertEqual(motion.artworkExpansion, 0.839245, accuracy: 0.001)
        XCTAssertEqual(frame.width / frame.height, 0.75, accuracy: 0.0001)
        XCTAssertEqual(motion.compactOpacity(travel: 225, gap: 8), 0)
        XCTAssertEqual(motion.controlsOpacity, 0)
        XCTAssertFalse(motion.acceptsControls)
        motion.settle(open: true, now: 0, animated: false)
        XCTAssertEqual(motion.coverFrame(from: mini, to: full), full)
        XCTAssertTrue(motion.acceptsControls)
        motion.drag(translation: 350, travel: 700, reduceMotion: false)
        XCTAssertEqual(motion.coverFrame(from: mini, to: full), frame)
    }

    func testArtworkDoesNotFollowThePlayersSafeAreaOrTranslationTwice() {
        let bounds = CGRect(x: 17, y: 59, width: 402, height: 815)
        let mini = CGRect(x: 33, y: 737, width: 240, height: 44)
        let miniCover = CGRect(x: 20, y: 680, width: 32, height: 40) // local to the stage
        let expanded = CGRect(x: 100, y: 167, width: 202, height: 254) // window coordinates
        var motion = PlayerSheetMotion()
        motion.settle(open: true, now: 0, animated: false)
        // A short drag, followed by the return to the expanded player.
        for distance: CGFloat in [0, 18, 74, 111, 146, 160, 109, 75, 51, 0] {
            motion.drag(translation: distance, travel: 737, reduceMotion: false)
            let placement = PlayerSheetPlacement(bounds: bounds, mini: mini, expansion: motion.expansion)
            let displayed = expanded.offsetBy(dx: 0, dy: distance * 678 / 737)
            let destination = placement.coverDestination(for: displayed)
            XCTAssertEqual(destination.minX, 83, accuracy: 0.001)
            XCTAssertEqual(destination.minY, 108, accuracy: 0.001)
            let cover = motion.coverFrame(from: miniCover, to: destination)
            XCTAssertEqual(cover.minY + bounds.minY, 167 + distance * 572 / 737, accuracy: 0.001)
        }
    }

    func testCoverDestinationSurvivesRelayoutAndAnInterruptedSettle() {
        var motion = PlayerSheetMotion()
        motion.settle(open: true, now: 0, animated: true)
        motion.advance(to: PlayerSheetMotion.settlingDuration * 0.5)
        let portrait = PlayerSheetPlacement(bounds: CGRect(x: 0, y: 59, width: 402, height: 815),
                                            mini: CGRect(x: 16, y: 737, width: 370, height: 44),
                                            expansion: motion.expansion)
        let before = CGRect(x: 100, y: 167 + 678 * (1 - motion.expansion), width: 202, height: 254)
        XCTAssertEqual(portrait.coverDestination(for: before).minY, 108, accuracy: 0.001)
        let landscape = CGRect(x: 54, y: 0, width: 744, height: 402)
        let mini = CGRect(x: 64, y: 310, width: 724, height: 44)
        let displayed = CGRect(x: 320, y: 96, width: 120, height: 150)
        for drag: CGFloat in [0, 60, -20] {
            motion.drag(translation: drag, travel: 310, reduceMotion: false)
            let placement = PlayerSheetPlacement(bounds: landscape, mini: mini, expansion: motion.expansion)
            let moving = displayed.offsetBy(dx: 0, dy: 310 * (1 - motion.expansion))
            let target = placement.coverDestination(for: moving)
            XCTAssertEqual(target.minX, 266, accuracy: 0.001)
            XCTAssertEqual(target.minY, 96, accuracy: 0.001)
            XCTAssertEqual(target.size, displayed.size)
        }
    }

    func testControlsAreNotActionableDuringDragOrBeforeTheLateFade() {
        var motion = PlayerSheetMotion()
        motion.drag(translation: -780, travel: 1_000, reduceMotion: false)
        XCTAssertEqual(motion.controlsOpacity, 0)
        motion.drag(translation: -890, travel: 1_000, reduceMotion: false)
        XCTAssertEqual(motion.controlsOpacity, 0.5, accuracy: 0.001)
        XCTAssertFalse(motion.acceptsControls)
        motion.drag(translation: -960, travel: 1_000, reduceMotion: false)
        XCTAssertFalse(motion.acceptsControls)
        motion.settle(open: true, now: 1, animated: true)
        XCTAssertTrue(motion.acceptsControls)
        motion.settle(open: false, now: 1.01, animated: true)
        XCTAssertFalse(motion.acceptsControls)
        XCTAssertTrue(motion.presented)
        motion.advance(to: 2)
        XCTAssertFalse(motion.presented)
    }

    func testSurfaceAndClippingMaskTrackTheSameTravelInBothDirections() {
        let screen = CGSize(width: 390, height: 844)
        let mini = CGRect(x: 16, y: 695, width: 358, height: 44)
        var opening = PlayerSheetMotion()
        var closing = PlayerSheetMotion()
        closing.settle(open: true, now: 0, animated: false)
        for step in 0...100 {
            let p = CGFloat(step) / 100
            opening.drag(translation: -mini.minY * p, travel: mini.minY, reduceMotion: false)
            closing.drag(translation: mini.minY * (1 - p), travel: mini.minY, reduceMotion: false)
            let frame = opening.surfaceFrame(from: mini, in: screen)
            let reverse = closing.surfaceFrame(from: mini, in: screen)
            XCTAssertEqual(frame.minY, mini.minY * (1 - p), accuracy: 0.001)
            XCTAssertEqual(frame.maxY, mini.maxY + (screen.height - mini.maxY) * p, accuracy: 0.001)
            XCTAssertEqual(frame.minX, reverse.minX, accuracy: 0.001)
            XCTAssertEqual(frame.width, reverse.width, accuracy: 0.001)
            XCTAssertEqual(frame.height, reverse.height, accuracy: 0.001)
        }
        XCTAssertEqual(opening.surfaceFrame(from: mini, in: screen), CGRect(origin: .zero, size: screen))
    }

    func testReverseMidSettleStartsAtLastVisibleFrameAndInvalidatesOldDestination() {
        var motion = PlayerSheetMotion()
        motion.settle(open: true, now: 1, animated: true)
        motion.advance(to: 1.075)
        let interrupted = motion.expansion
        XCTAssertEqual(interrupted, 0.577573, accuracy: 0.001)
        motion.drag(translation: 100, travel: 500, reduceMotion: false)
        XCTAssertEqual(motion.expansion, interrupted - 0.2, accuracy: 0.0001)
        XCTAssertNil(motion.destination)
        motion.advance(to: 2)
        XCTAssertEqual(motion.expansion, interrupted - 0.2, accuracy: 0.0001)
        XCTAssertFalse(motion.shouldOpen(translation: 100, travel: 500, velocity: 300))
        motion.settle(open: false, now: 2, animated: true)
        motion.advance(to: 2.1)
        let returning = motion.expansion
        XCTAssertLessThan(returning, interrupted - 0.2)
        motion.drag(translation: -150, travel: 500, reduceMotion: false)
        XCTAssertEqual(motion.expansion, returning + 0.3, accuracy: 0.0001)
        XCTAssertTrue(motion.shouldOpen(translation: -150, travel: 500, velocity: 0))
        motion.settle(open: true, now: 2.1, animated: true)
        motion.advance(to: 2.5)
        XCTAssertEqual(motion.expansion, 1)
        XCTAssertFalse(motion.isMoving)
    }

    func testRepeatedOpenDoesNotRestartSettleAndCancelledDragReturnsToOrigin() {
        var motion = PlayerSheetMotion()
        motion.settle(open: true, now: 1, animated: true)
        motion.advance(to: 1.1)
        motion.settle(open: true, now: 1.1, animated: true)
        motion.advance(to: 1.31)
        XCTAssertTrue(motion.acceptsControls)
        XCTAssertFalse(motion.isMoving)
        motion.drag(translation: 900, travel: 500, reduceMotion: false)
        XCTAssertEqual(motion.expansion, 0)
        XCTAssertTrue(motion.presented)
        motion.settle(open: true, now: 3, animated: true)
        motion.advance(to: 3.31)
        XCTAssertEqual(motion.expansion, 1)
    }

    func testReduceMotionStillAcceptsSwipesWithoutIntermediateFrames() {
        var motion = PlayerSheetMotion()
        motion.drag(translation: -250, travel: 600, reduceMotion: true)
        XCTAssertEqual(motion.expansion, 0)
        XCTAssertFalse(motion.presented)
        let open = motion.shouldOpen(translation: -250, travel: 600, velocity: 0)
        motion.settle(open: open, now: 0, animated: false)
        XCTAssertEqual(motion.expansion, 1)
        XCTAssertFalse(motion.isMoving)
        motion.drag(translation: 320, travel: 600, reduceMotion: true)
        XCTAssertEqual(motion.expansion, 1)
        let keepOpen = motion.shouldOpen(translation: 320, travel: 600, velocity: 0)
        motion.settle(open: keepOpen, now: 0, animated: false)
        XCTAssertFalse(motion.presented)
    }

    @MainActor func testAccessoryDragReleasesOrCancelsWithoutLeavingAnInaccessibleOverlay() {
        let sheet = PlayerSheetController(), compact = UUID(), full = UUID()
        sheet.miniFrame = CGRect(x: 16, y: 737, width: 360, height: 44)
        sheet.beginDrag(owner: compact, translation: -10, reduceMotion: false)
        XCTAssertTrue(sheet.phase.fromMini)
        sheet.updateDrag(owner: compact, translation: -73.7, reduceMotion: false)
        XCTAssertEqual(sheet.motion.expansion, 0.1, accuracy: 0.001)
        sheet.cancelDrag(owner: full, open: true, animated: false)
        XCTAssertTrue(sheet.phase.dragging)
        XCTAssertEqual(sheet.endDrag(owner: compact, translation: -73.7, velocity: 0, animated: false), false)
        XCTAssertFalse(sheet.phase.presented)
        XCTAssertFalse(sheet.phase.moving)
        sheet.beginDrag(owner: compact, translation: -10, reduceMotion: false)
        sheet.cancelDrag(owner: compact, open: false, animated: false)
        XCTAssertFalse(sheet.phase.presented)
        XCTAssertFalse(sheet.phase.moving)
        XCTAssertNil(sheet.endDrag(owner: compact, translation: -500, velocity: 0, animated: false))
    }

    @MainActor func testExpandedPlayerRecoversAfterInterruptedPanAndIgnoresLateMovement() {
        let sheet = PlayerSheetController(), compact = UUID(), full = UUID()
        sheet.miniFrame = CGRect(x: 16, y: 737, width: 360, height: 44)
        sheet.beginDrag(owner: compact, translation: -10, reduceMotion: false)
        XCTAssertEqual(sheet.endDrag(owner: compact, translation: -280, velocity: 0, animated: false), true)
        XCTAssertTrue(sheet.phase.acceptsControls)
        sheet.beginDrag(owner: full, translation: 74, reduceMotion: false)
        XCTAssertFalse(sheet.phase.acceptsControls)
        sheet.settle(open: true, animated: false) // scene became inactive
        sheet.updateDrag(owner: full, translation: 500, reduceMotion: false)
        XCTAssertNil(sheet.endDrag(owner: full, translation: 500, velocity: 0, animated: false))
        XCTAssertTrue(sheet.phase.acceptsControls)
        XCTAssertEqual(sheet.motion.expansion, 1)
        sheet.beginDrag(owner: full, translation: 10, reduceMotion: false)
        XCTAssertEqual(sheet.endDrag(owner: full, translation: 280, velocity: 0, animated: false), false)
        XCTAssertFalse(sheet.phase.presented)
    }

    func testTitleDetailsPinsRecordingAndBackReturnsDirectlyToPlayer() {
        var navigation = PlayerNavigation()
        navigation.details(for: "recording-a")
        navigation.details(for: "recording-a")
        XCTAssertEqual(navigation.path, [.details(bookID: "recording-a")])
        navigation.details(for: "recording-b")
        navigation.path.removeLast()
        XCTAssertEqual(navigation.path, [.details(bookID: "recording-a")])
        navigation.returnToPlayer()
        XCTAssertTrue(navigation.path.isEmpty)
    }

    func testWarmAppearancesRespectSystemContrastAndTransientNightOverride() {
        let system = ListenerAppearance.system
        let day = system.palette(system: .light, contrast: .standard)
        let night = system.palette(system: .dark, contrast: .standard)
        XCTAssertEqual(day.background, Color(hex: 0xF6EBDD))
        XCTAssertEqual(night.background, Color(hex: 0x241C17))
        XCTAssertEqual(day.compactPlayerFill, day.surfaceContainer)
        XCTAssertEqual(night.compactPlayerFill, night.surfaceContainer)
        let override = ListenerAppearance.light.resolved(nighttimeBlackActive: true)
        XCTAssertEqual(override.scheme, .dark)
        let oled = override.palette(system: .light, contrast: .standard)
        XCTAssertEqual(oled.surface, .black)
        XCTAssertEqual(oled.surfaceContainerHigh, .black)
        XCTAssertEqual(oled.compactPlayerFill, Color(hex: 0x1B1511))
        XCTAssertEqual(oled.primary, night.primary)
        XCTAssertEqual(ListenerAppearance.light.resolved(nighttimeBlackActive: false).scheme, .light)
        let high = system.palette(system: .dark, contrast: .increased)
        XCTAssertEqual(high.onSurfaceVariant, high.onSurface)
        XCTAssertEqual(day.playerTintOpacity(enabled: true, expansion: 0.5, contrast: .standard), 0.19, accuracy: 0.001)
        XCTAssertEqual(night.playerTintOpacity(enabled: false, expansion: 1, contrast: .standard), 0)
        XCTAssertEqual(oled.playerTintOpacity(enabled: true, expansion: 1, contrast: .standard), 0)
        XCTAssertEqual(high.playerTintOpacity(enabled: true, expansion: 1, contrast: .increased), 0)
    }

    @MainActor func testProminentLabelsHaveReadableContrastInAllAppearances() {
        func luminance(_ color: Color) -> Double {
            var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0, opacity: CGFloat = 0
            XCTAssertTrue(UIColor(color).getRed(&red, green: &green, blue: &blue, alpha: &opacity))
            XCTAssertEqual(opacity, 1)
            func linear(_ value: CGFloat) -> Double {
                let c = Double(value)
                return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
        }
        for palette in [ListenerPalette.light, .dark, .black] {
            let fill = luminance(palette.primary), label = luminance(palette.onPrimary)
            XCTAssertGreaterThanOrEqual((max(fill, label) + 0.05) / (min(fill, label) + 0.05), 4.5)
        }
    }

    func testArtworkPreferenceDefaultsOnAndSurvivesReopeningTheStore() throws {
        let suite = "test-player-appearance-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        func preference(_ defaults: UserDefaults) -> AppStorage<Bool> {
            AppStorage(wrappedValue: ListenerAppearance.defaultGradient, ListenerAppearance.gradientKey, store: defaults)
        }
        let setting = preference(defaults)
        XCTAssertTrue(setting.wrappedValue)
        setting.wrappedValue = false
        XCTAssertFalse(preference(try XCTUnwrap(UserDefaults(suiteName: suite))).wrappedValue)
    }

    @MainActor func testArtworkFitsPortraitAndSquareWithoutStretchAndSamplesOnlyColor() throws {
        let viewport = CGSize(width: 390, height: 700)
        let placeholder = PlayerSheetArtwork().expandedSize(viewport: viewport, large: false, accessibility: false)
        for ratio: CGFloat in [0.7, 1] {
            let size = CGSize(width: 100 * ratio, height: 100)
            let image = UIGraphicsImageRenderer(size: size).image { context in
                UIColor.red.setFill()
                context.fill(CGRect(origin: .zero, size: size))
                UIColor.white.setFill()
                context.fill(CGRect(x: 0, y: 0, width: size.width * 0.5, height: size.height))
            }
            let tint = try XCTUnwrap(PlayerArtworkTint.sample(image.cgImage))
            XCTAssertEqual(tint.red, 1, accuracy: 0.02)
            XCTAssertEqual(tint.green, 0, accuracy: 0.02)
            XCTAssertEqual(tint.blue, 0, accuracy: 0.02)
            let artwork = PlayerSheetArtwork(image: image)
            let slot = CGRect(x: 24, y: 687, width: 32, height: 40)
            let compact = artwork.fitted(in: slot)
            XCTAssertEqual(compact.midX, slot.midX, accuracy: 0.001)
            XCTAssertEqual(compact.midY, slot.midY, accuracy: 0.001)
            XCTAssertEqual(compact.width / compact.height, ratio, accuracy: 0.001)
            let normal = artwork.expandedSize(viewport: viewport, large: false, accessibility: false)
            let large = artwork.expandedSize(viewport: viewport, large: true, accessibility: false)
            XCTAssertGreaterThan(large.height, normal.height)
            XCTAssertLessThan(placeholder.height, normal.height)
            XCTAssertEqual(normal.width / normal.height, ratio, accuracy: 0.001)
            XCTAssertEqual(large.width / large.height, ratio, accuracy: 0.001)
            XCTAssertLessThanOrEqual(large.width, viewport.width - 48)
        }
        let gray = UIGraphicsImageRenderer(size: CGSize(width: 24, height: 24)).image { context in
            UIColor.gray.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 24, height: 24))
        }
        XCTAssertNil(PlayerArtworkTint.sample(gray.cgImage))
    }
}
