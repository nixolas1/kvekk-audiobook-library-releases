import SwiftUI
import UIKit

extension PlaybackService {
    var coverProgress: Double? {
        guard let position = bookPositionSeconds, position.isFinite,
              let duration = bookDurationSeconds, duration.isFinite, duration > 0 else { return nil }
        return min(1, max(0, position / duration))
    }
}

/// One recording-scoped image feeds the accessory, the moving cover and its
/// destination. A user-selected local cover takes precedence over remote art.
struct PlayerArtworkSource: Equatable {
    let bookID: String
    let remote: String?
    let localID: String?

    @MainActor func load(covers: UserCoverStore?) async -> PlayerSheetArtwork {
        let image: UIImage?
        if localID != nil {
            image = await covers?.image(bookID: bookID)
        } else if let url = BookArtworkLoader.address(remote) {
            image = try? await BookArtworkLoader.shared.image(for: url).image
        } else {
            image = nil
        }
        guard let image, !Task.isCancelled else { return PlayerSheetArtwork() }
        let sample = BookArtworkImage(image: image)
        let tint = await Task.detached(priority: .utility) { PlayerArtworkTint.sample(sample.image.cgImage) }.value
        return PlayerSheetArtwork(image: image, tint: tint)
    }
}

/// Saturation and alpha weight a small, bounded sRGB sample. Black, gray and
/// transparent pixels should not turn a colorful dust jacket into a gray wash.
struct PlayerArtworkTint: Equatable, Sendable {
    let red: Double
    let green: Double
    let blue: Double

    static func sample(_ image: CGImage?) -> Self? {
        let side = 12
        guard let image, let space = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(data: nil, width: side, height: side, bitsPerComponent: 8,
                                      bytesPerRow: side * 4, space: space,
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue |
                                        CGBitmapInfo.byteOrder32Big.rawValue),
              let data = context.data else { return nil }
        defer { withExtendedLifetime(context) {} }
        context.interpolationQuality = .none
        context.setBlendMode(.copy)
        context.draw(image, in: CGRect(x: 0, y: 0, width: CGFloat(side), height: CGFloat(side)))
        let pixels = data.assumingMemoryBound(to: UInt8.self)
        var red = 0.0, green = 0.0, blue = 0.0, total = 0.0
        for index in stride(from: 0, to: side * side * 4, by: 4) {
            let alpha = Double(pixels[index + 3])
            guard alpha > 0 else { continue }
            let r = Double(pixels[index]) / alpha, g = Double(pixels[index + 1]) / alpha
            let b = Double(pixels[index + 2]) / alpha
            let high = max(r, g, b)
            let weight = (high - min(r, g, b)) * alpha / 255
            guard high > 0.12, weight > 0.08 else { continue }
            red += r * weight
            green += g * weight
            blue += b * weight
            total += weight
        }
        guard total > 0 else { return nil }
        return Self(red: red / total, green: green / total, blue: blue / total)
    }

    var color: Color { Color(red: red, green: green, blue: blue) }
}

struct PlayerSheetArtwork {
    var image: UIImage?
    var tint: PlayerArtworkTint?
    var ratio: CGFloat {
        guard let image, image.size.height > 0, image.size.width > 0 else { return 0.75 }
        return image.size.width / image.size.height
    }

    func fitted(width: CGFloat, height: CGFloat) -> CGSize {
        let width = min(width, height * ratio)
        return CGSize(width: width, height: width / ratio)
    }

    func fitted(in slot: CGRect) -> CGRect {
        let size = fitted(width: slot.width, height: slot.height)
        return CGRect(x: slot.midX - size.width / 2, y: slot.midY - size.height / 2,
                      width: size.width, height: size.height)
    }

    func expandedSize(viewport: CGSize, large: Bool, accessibility: Bool) -> CGSize {
        let maxHeight = accessibility ? 180 : min(large ? 350 : 300, max(100, viewport.height * (large ? 0.44 : 0.35)))
        let maxWidth = min(large ? 360 : 320, max(0, viewport.width - (viewport.width < 360 ? 32 : 48)))
        return fitted(width: maxWidth, height: image == nil ? maxHeight * 0.8 : maxHeight)
    }
}

struct PlayerCoverFace: View {
    let artwork: PlayerSheetArtwork
    let title: String
    let size: CGSize
    let expansion: CGFloat
    var progress: Double? = nil
    var progressOpacity: Double = 1
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        Group {
            if let image = artwork.image {
                Image(uiImage: image).resizable().scaledToFit()
            } else {
                // Scale a single placeholder layout to avoid reflowing its title
                // on every frame as the cover moves across the screen.
                BookCover(title: title, elevated: true)
                    .frame(width: 150, height: 200)
                    .scaleEffect(size.height / 200)
            }
        }
        .frame(width: size.width, height: size.height)
        .overlay(alignment: .bottom) {
            if let progress {
                GeometryReader { proxy in
                    ZStack(alignment: .leading) {
                        Color.black.opacity(0.32)
                        palette.primary.opacity(0.82).frame(width: proxy.size.width * min(1, max(0, progress)))
                    }
                }.frame(height: 8).opacity(progressOpacity)
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 5 + 5 * expansion))
        .shadow(color: .black.opacity(0.2 * Double(expansion)), radius: 12 * expansion, y: 4 * expansion)
        .accessibilityHidden(true)
    }
}

struct PlayerSheetBackground: View {
    let expansion: CGFloat
    let tint: PlayerArtworkTint?
    @Environment(\.listenerPalette) private var palette
    @Environment(\.colorSchemeContrast) private var contrast
    @AppStorage(ListenerAppearance.gradientKey) private var gradient = ListenerAppearance.defaultGradient

    var body: some View {
        ZStack {
            palette.compactPlayerFill
            palette.background.opacity(Double(expansion))
            let opacity = palette.playerTintOpacity(enabled: gradient, expansion: expansion, contrast: contrast)
            if opacity > 0 {
                LinearGradient(colors: [(tint?.color ?? palette.primary).opacity(opacity), .clear],
                               startPoint: .top, endPoint: UnitPoint(x: 0.5, y: 0.8))
            }
        }.accessibilityHidden(true)
    }
}
