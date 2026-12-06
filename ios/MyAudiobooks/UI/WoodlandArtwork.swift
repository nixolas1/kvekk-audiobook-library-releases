import SwiftUI

/// Authored vector geometry follows the Android woodland world; all assets stay bundled.
struct WoodlandArtwork: View {
    enum Variant { case ready, folder }
    var variant: Variant = .ready
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        Canvas { context, size in
            let scale = min(size.width / 360, size.height / 220)
            context.translateBy(x: (size.width - 360 * scale) / 2, y: (size.height - 220 * scale) / 2); context.scaleBy(x: scale, y: scale)
            WoodlandDrawing.landscape(&context, dark: scheme == .dark)
            for (x, y, color) in [(90.0, 96.0, Color(hex: 0x7D966B)), (238.0, 145.0, Color(hex: 0xB86B46)), (282.0, 66.0, Color(hex: 0x79513D))] {
                WoodlandDrawing.frog(&context, at: CGPoint(x: x, y: y), width: 22, color: color)
            }
            if variant == .folder {
                let rect = CGRect(x: 125, y: 117, width: 83, height: 56)
                context.fill(Path(roundedRect: rect, cornerRadius: 7), with: .color(Color(hex: 0xD6AB69)))
                context.fill(Path(roundedRect: CGRect(x: 131, y: 111, width: 35, height: 15), cornerRadius: 4), with: .color(Color(hex: 0xD6AB69)))
                context.draw(Text("AUDIO").font(.system(size: 11, weight: .semibold)).foregroundStyle(Color(hex: 0x38281F)), at: CGPoint(x: 167, y: 147))
            }
        }.accessibilityHidden(true)
    }
}

enum WoodlandDrawing {
    static func landscape(_ context: inout GraphicsContext, dark: Bool) {
        let green = Color(hex: dark ? 0x405541 : 0xA4B18A), water = Color(hex: dark ? 0x334B46 : 0xAEC5BA), bank = Color(hex: dark ? 0x5A4D39 : 0xDECAA4)
        var shore = Path(); shore.move(to: CGPoint(x: 0,y: 77)); shore.addCurve(to: CGPoint(x: 360,y: 190), control1: CGPoint(x: 170,y: 38), control2: CGPoint(x: 124,y: 202)); shore.addLine(to: CGPoint(x: 360,y: 220)); shore.addLine(to: CGPoint(x: 0,y: 220)); shore.closeSubpath()
        context.fill(shore, with: .color(bank))
        context.fill(Path(ellipseIn: CGRect(x: 120,y: 80,width: 215,height: 117)), with: .color(water))
        for (x,y,w,h) in [(15.0,14.0,84.0,97.0),(65,22,72,82),(272,13,78,104),(314,35,59,79)] {
            context.fill(Path(roundedRect: CGRect(x: x+w*0.45,y: y+44,width: 8,height: h-22),cornerRadius: 4), with: .color(Color(hex: dark ? 0x77604B : 0x79513D)))
            var crown = Path(); crown.move(to: CGPoint(x:x+w*0.5,y:y)); crown.addCurve(to: CGPoint(x:x+w,y:y+h*0.55),control1: CGPoint(x:x+w*0.85,y:y-2),control2: CGPoint(x:x+w*1.1,y:y+h*0.35)); crown.addCurve(to: CGPoint(x:x,y:y+h*0.55),control1: CGPoint(x:x+w*0.9,y:y+h*0.9),control2: CGPoint(x:x-w*0.1,y:y+h*0.92)); crown.addCurve(to: CGPoint(x:x+w*0.5,y:y),control1: CGPoint(x:x-w*0.08,y:y+h*0.2),control2: CGPoint(x:x+w*0.2,y:y)); context.fill(crown, with: .color(green))
        }
        for (x,y,w) in [(159.0,141.0,36.0),(263,111,27),(207,174,29)] {
            context.fill(Path(ellipseIn: CGRect(x:x,y:y,width:w,height:10)), with:.color(Color(hex:dark ? 0x647357 : 0x7D966B)))
        }
        for x in stride(from: 24.0, through: 340, by: 43) {
            let y = 200 + sin(x) * 8
            var reed = Path(); reed.move(to: CGPoint(x:x,y:y)); reed.addQuadCurve(to:CGPoint(x:x-5,y:y-17),control:CGPoint(x:x-2,y:y-14)); reed.move(to:CGPoint(x:x,y:y)); reed.addQuadCurve(to:CGPoint(x:x+7,y:y-12),control:CGPoint(x:x+2,y:y-10)); context.stroke(reed,with:.color(green),lineWidth:2)
        }
    }
    static func frog(_ context: inout GraphicsContext, at point: CGPoint, width: CGFloat, color: Color, squash: CGFloat = 1, mirrored: Bool = false) {
        var c = context
        c.translateBy(x: point.x, y: point.y); c.scaleBy(x: width / 100 * (mirrored ? -1 : 1), y: width / 100 * squash); c.translateBy(x: -50, y: -100)
        var frog = Path(); frog.move(to:CGPoint(x:8,y:83)); frog.addCurve(to:CGPoint(x:5,y:64),control1:CGPoint(x:3,y:77),control2:CGPoint(x:0,y:70)); frog.addCurve(to:CGPoint(x:24,y:63),control1:CGPoint(x:10,y:58),control2:CGPoint(x:17,y:59)); frog.addCurve(to:CGPoint(x:24,y:42),control1:CGPoint(x:17,y:55),control2:CGPoint(x:18,y:47)); frog.addCurve(to:CGPoint(x:29,y:20),control1:CGPoint(x:18,y:34),control2:CGPoint(x:20,y:22)); frog.addCurve(to:CGPoint(x:44,y:30),control1:CGPoint(x:39,y:17),control2:CGPoint(x:43,y:24)); frog.addCurve(to:CGPoint(x:59,y:30),control1:CGPoint(x:49,y:29),control2:CGPoint(x:54,y:29)); frog.addCurve(to:CGPoint(x:73,y:20),control1:CGPoint(x:60,y:23),control2:CGPoint(x:66,y:18)); frog.addCurve(to:CGPoint(x:79,y:42),control1:CGPoint(x:83,y:22),control2:CGPoint(x:85,y:34)); frog.addCurve(to:CGPoint(x:79,y:63),control1:CGPoint(x:86,y:48),control2:CGPoint(x:85,y:57)); frog.addCurve(to:CGPoint(x:98,y:65),control1:CGPoint(x:87,y:59),control2:CGPoint(x:94,y:59)); frog.addCurve(to:CGPoint(x:85,y:91),control1:CGPoint(x:103,y:73),control2:CGPoint(x:94,y:83)); frog.addLine(to:CGPoint(x:94,y:91)); frog.addCurve(to:CGPoint(x:94,y:99),control1:CGPoint(x:102,y:91),control2:CGPoint(x:102,y:99)); frog.addLine(to:CGPoint(x:8,y:99)); frog.addCurve(to:CGPoint(x:8,y:91),control1:CGPoint(x:0,y:99),control2:CGPoint(x:0,y:91)); frog.addLine(to:CGPoint(x:16,y:91)); frog.closeSubpath(); c.fill(frog,with:.color(color))
        for x in [28.0,68] { c.fill(Path(CGRect(x:x-3,y:25,width:15,height:15)),with:.color(Color(hex:0xFFF8EF))); c.fill(Path(CGRect(x:x+3,y:29,width:6,height:7)),with:.color(Color(hex:0x38281F))) }
    }
}
