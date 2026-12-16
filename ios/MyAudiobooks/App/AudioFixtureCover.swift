#if DEBUG
import UIKit

extension AudioFixture {
    /// A blue fjord jacket makes artwork tint distinguishable from both warm
    /// app palettes. It goes through the same local cover store as a photo.
    @MainActor static func cover() -> Data {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        let size = CGSize(width: 480, height: 600)
        return UIGraphicsImageRenderer(size: size, format: format).pngData { renderer in
            let context = renderer.cgContext
            if ProcessInfo.processInfo.arguments.contains("-seed-cover-bands") {
                let colors: [UIColor] = [.systemRed, .systemGreen, .systemBlue]
                for (index, color) in colors.enumerated() {
                    context.setFillColor(color.cgColor)
                    context.fill(CGRect(x: 0, y: CGFloat(index) * 200, width: size.width, height: 200))
                }
                return
            }
            let sky = UIColor(red: 0.05, green: 0.35, blue: 0.57, alpha: 1)
            let sea = UIColor(red: 0.06, green: 0.57, blue: 0.69, alpha: 1)
            let ridge = UIColor(red: 0.03, green: 0.21, blue: 0.37, alpha: 1)
            let moon = UIColor(red: 1, green: 0.88, blue: 0.62, alpha: 1)
            context.setFillColor(sky.cgColor)
            context.fill(CGRect(origin: .zero, size: size))
            context.setFillColor(moon.cgColor)
            context.fillEllipse(in: CGRect(x: 263, y: 244, width: 130, height: 130))

            func mountain(_ color: UIColor, _ points: [(CGFloat, CGFloat)]) {
                context.beginPath()
                context.addLines(between: points.map { CGPoint(x: $0.0, y: $0.1) })
                context.closePath()
                context.setFillColor(color.cgColor)
                context.fillPath()
            }
            mountain(sea, [(0, 390), (0, 325), (128, 220), (305, 390)])
            mountain(ridge, [(0, 390), (0, 258), (76, 302), (103, 292), (241, 390)])
            mountain(ridge, [(360, 390), (423, 317), (480, 284), (480, 390)])
            context.setFillColor(sea.cgColor)
            context.fill(CGRect(x: 0, y: 390, width: 480, height: 210))
            context.setFillColor(moon.cgColor)
            for (level, width) in [85, 60, 110, 72, 46, 64, 28].enumerated() {
                context.fill(CGRect(x: 328 - CGFloat(width) / 2, y: 401 + CGFloat(level) * 13,
                                    width: CGFloat(width), height: 4))
            }
            mountain(ridge, [(0, 600), (0, 426), (119, 465), (91, 480), (348, 600)])

            let font = UIFont(name: "Georgia-Bold", size: 77) ?? .systemFont(ofSize: 77, weight: .bold)
            let type: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: UIColor.white]
            ("Listening" as NSString).draw(at: CGPoint(x: 37, y: 31), withAttributes: type)
            ("fixture" as NSString).draw(at: CGPoint(x: 37, y: 111), withAttributes: type)
        }
    }
}
#endif
