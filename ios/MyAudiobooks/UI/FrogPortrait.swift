import SwiftUI

struct FrogPaint {
    let skin: Color
    let shadow: Color
    let belly: Color

    init(_ color: FrogChoice) {
        let values: (UInt32, UInt32, UInt32)
        switch color {
        case .leaf: values = (0x9CDB65, 0x5BA657, 0xF3F5B3)
        case .mint: values = (0x61D1AB, 0x29977F, 0xDCF6BA)
        case .sky: values = (0x78D1ED, 0x4399BB, 0xDBF7E8)
        case .peach: values = (0xFAAC80, 0xDD765C, 0xFFF0C2)
        case .lilac: values = (0xC4A5EB, 0x916ABA, 0xFFF0DA)
        case .honey: values = (0xF2CE58, 0xD89233, 0xFFF4BD)
        case .coral: values = (0xFF8877, 0xD65856, 0xFFE2BE)
        case .cocoa: values = (0xC58F69, 0x8A594A, 0xFFDFAD)
        case .lagoon: values = (0x2DB8B1, 0x087E89, 0xC6F7DE)
        case .rose: values = (0xF79CC3, 0xCB5C8D, 0xFFE2D9)
        case .blueberry: values = (0x879BEA, 0x5264B1, 0xE8E5FF)
        case .moonlight: values = (0xE3E9EE, 0x9CABC4, 0xFFF9DD)
        default: preconditionFailure("Expected a frog color")
        }
        skin = Color(hex: values.0)
        shadow = Color(hex: values.1)
        belly = Color(hex: values.2)
    }
}

struct FrogPortraitView: View {
    let look: FrogAvatar
    var onLily = false

    var body: some View {
        let art = FrogPortrait(look, onLily: onLily)
        Canvas { context, size in
            let width = min(size.width / (onLily ? 1.1 : 1), size.height / (onLily ? 0.9 : 0.82))
            let feet = CGPoint(x: size.width / 2, y: size.height / 2 + width * (onLily ? 0.33 : 0.37))
            art.draw(in: &context, feet: feet, width: width)
        }.accessibilityHidden(true)
    }
}

/// Geometry expressed in the same 100-unit coordinates as the Android portrait.
private extension Path {
    mutating func moveTo(_ x: CGFloat, _ y: CGFloat) { move(to: CGPoint(x: x, y: y)) }
    mutating func lineTo(_ x: CGFloat, _ y: CGFloat) { addLine(to: CGPoint(x: x, y: y)) }
    mutating func quadraticTo(_ cx: CGFloat, _ cy: CGFloat, _ x: CGFloat, _ y: CGFloat) {
        addQuadCurve(to: CGPoint(x: x, y: y), control: CGPoint(x: cx, y: cy))
    }
    mutating func cubicTo(_ ax: CGFloat, _ ay: CGFloat, _ bx: CGFloat, _ by: CGFloat, _ x: CGFloat, _ y: CGFloat) {
        addCurve(to: CGPoint(x: x, y: y), control1: CGPoint(x: ax, y: ay), control2: CGPoint(x: bx, y: by))
    }
}

/// Build paths once for the game. The feet rest at (50, 78) and the mouth is at (50, 50).
struct FrogPortrait {
    private struct Layer {
        let path: Path
        let fill: Color?
        let edge: Color?
        let stroke: StrokeStyle
    }
    private var layers: [Layer] = []
    private let look: FrogAvatar
    private let ink = Color(hex: 0x173E3D)
    private let skin: Color
    private let shadow: Color
    private let belly: Color

    init(_ look: FrogAvatar, onLily: Bool = false) {
        self.look = look
        let paint = FrogPaint(look[.color])
        skin = paint.skin
        shadow = paint.shadow
        belly = paint.belly
        if onLily { lily() }
        body()
        type()
        cheeks()
        mood()
        hat()
        glasses()
        neckwear()
    }

    func draw(in context: inout GraphicsContext, feet: CGPoint, width: CGFloat) {
        var canvas = context
        canvas.translateBy(x: feet.x - width / 2, y: feet.y - width * 0.78)
        canvas.scaleBy(x: width / 100, y: width / 100)
        for layer in layers {
            if let fill = layer.fill { canvas.fill(layer.path, with: .color(fill)) }
            if let edge = layer.edge { canvas.stroke(layer.path, with: .color(edge), style: layer.stroke) }
        }
    }

    private mutating func path(_ fill: Color?, _ edge: Color? = Color(hex: 0x173E3D), _ weight: CGFloat = 2.2,
                               _ build: (inout Path) -> Void) {
        var shape = Path()
        build(&shape)
        let stroke = StrokeStyle(lineWidth: weight, lineCap: .round, lineJoin: .round)
        layers.append(Layer(path: shape, fill: fill, edge: edge, stroke: stroke))
    }

    private mutating func oval(_ x: CGFloat, _ y: CGFloat, _ rx: CGFloat, _ ry: CGFloat, _ fill: Color?,
                               _ edge: Color? = nil, _ weight: CGFloat = 2) {
        path(fill, edge, weight) { $0.addEllipse(in: CGRect(x: x - rx, y: y - ry, width: 2 * rx, height: 2 * ry)) }
    }

    private mutating func box(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ r: CGFloat, _ fill: Color?,
                              _ edge: Color? = Color(hex: 0x173E3D), _ weight: CGFloat = 2) {
        path(fill, edge, weight) { $0.addRoundedRect(in: CGRect(x: x, y: y, width: w, height: h),
                                                     cornerSize: CGSize(width: r, height: r)) }
    }

    private mutating func lily() {
        path(nil, Color(hex: 0x69B8AE), 2.3) {
            $0.moveTo(1, 77); $0.quadraticTo(-9, 82, 7, 85); $0.moveTo(92, 86); $0.quadraticTo(108, 82, 101, 77)
        }
        path(Color(hex: 0x7FBC77), Color(hex: 0x326A57), 1.7) {
            $0.moveTo(78, 83); $0.lineTo(61, 79); $0.lineTo(84, 82); $0.cubicTo(103, 78, 87, 69, 51, 69)
            $0.cubicTo(4, 68, -9, 82, 29, 86); $0.quadraticTo(58, 90, 78, 83); $0.closeSubpath()
        }
        path(nil, Color(hex: 0xB0E199), 1.6) {
            $0.moveTo(17, 81); $0.quadraticTo(28, 84, 39, 83); $0.moveTo(75, 74); $0.lineTo(84, 76)
        }
        oval(50, 76, 35, 5, Color(hex: 0x438951))
    }

    private mutating func body() {
        path(shadow) {
            $0.moveTo(27, 73); $0.cubicTo(6, 84, -1, 58, 16, 54); $0.quadraticTo(25, 52, 34, 66); $0.moveTo(73, 73)
            $0.cubicTo(94, 84, 101, 58, 84, 54); $0.quadraticTo(75, 52, 66, 66)
        }
        path(skin) {
            $0.moveTo(15, 41); $0.cubicTo(11, 12, 39, 11, 45, 27); $0.quadraticTo(50, 26, 55, 27)
            $0.cubicTo(61, 11, 89, 12, 85, 41); $0.cubicTo(97, 52, 84, 61, 78, 63); $0.quadraticTo(75, 77, 50, 77)
            $0.quadraticTo(25, 77, 22, 63); $0.cubicTo(16, 61, 3, 52, 15, 41); $0.closeSubpath()
        }
        path(shadow, nil) {
            $0.moveTo(21, 57); $0.quadraticTo(50, 68, 79, 57); $0.quadraticTo(76, 76, 50, 76)
            $0.quadraticTo(24, 76, 21, 57); $0.closeSubpath()
        }
        path(belly, nil) {
            $0.moveTo(28, 68); $0.quadraticTo(29, 55, 50, 55); $0.quadraticTo(71, 55, 72, 68)
            $0.quadraticTo(68, 76, 50, 76); $0.quadraticTo(32, 76, 28, 68); $0.closeSubpath()
        }
        path(nil, belly, 2.1) {
            $0.moveTo(19, 28); $0.quadraticTo(22, 21, 29, 21); $0.moveTo(63, 23); $0.quadraticTo(67, 20, 72, 21)
        }
        path(skin) {
            $0.moveTo(26, 60); $0.quadraticTo(26, 66, 21, 70); $0.cubicTo(14, 68, 14, 76, 21, 75)
            $0.quadraticTo(25, 81, 30, 76); $0.quadraticTo(39, 80, 36, 72); $0.lineTo(38, 66)
        }
        path(skin) {
            $0.moveTo(74, 60); $0.quadraticTo(74, 66, 79, 70); $0.cubicTo(86, 68, 86, 76, 79, 75)
            $0.quadraticTo(75, 81, 70, 76); $0.quadraticTo(61, 80, 64, 72); $0.lineTo(62, 66)
        }
    }

    private mutating func type() {
        switch look[.type] {
        case .speckled:
            oval(47, 34, 3.7, 3.7, shadow)
            oval(55, 37, 2, 2, shadow)
            oval(52, 31, 1.4, 1.4, belly)
            oval(17, 47, 3, 3, shadow)
            oval(83, 47, 3, 3, shadow)
            oval(14, 62, 3.4, 3.4, belly)
            oval(20, 65, 1.7, 1.7, belly)
            oval(86, 62, 3.4, 3.4, belly)
            oval(80, 65, 1.7, 1.7, belly)
            oval(31, 66, 2.8, 2.8, shadow)
            oval(69, 66, 2.8, 2.8, shadow)
        case .tree:
            path(Color(hex: 0x26827C), nil) {
                $0.moveTo(12, 47); $0.quadraticTo(14, 23, 29, 23); $0.cubicTo(47, 23, 49, 42, 34, 46)
                $0.quadraticTo(15, 46, 14, 53); $0.closeSubpath(); $0.moveTo(88, 47); $0.quadraticTo(86, 23, 71, 23)
                $0.cubicTo(53, 23, 51, 42, 66, 46); $0.quadraticTo(85, 46, 86, 53); $0.closeSubpath()
            }
            path(nil, belly, 2.8) {
                $0.moveTo(14, 51); $0.quadraticTo(16, 46, 27, 46); $0.moveTo(86, 51); $0.quadraticTo(84, 46, 73, 46)
            }
            path(nil, belly, 3.2) { $0.moveTo(11, 64); $0.lineTo(18, 60); $0.moveTo(89, 64); $0.lineTo(82, 60) }
        case .tiger:
            path(ink, nil) {
                $0.moveTo(43, 28); $0.quadraticTo(50, 43, 47, 27); $0.quadraticTo(50, 26, 53, 27)
                $0.quadraticTo(50, 43, 57, 28); $0.lineTo(54, 39); $0.quadraticTo(50, 44, 46, 39); $0.closeSubpath()
                $0.moveTo(15, 41); $0.lineTo(23, 46); $0.lineTo(13, 45); $0.closeSubpath(); $0.moveTo(12, 50)
                $0.lineTo(25, 55); $0.lineTo(14, 55); $0.closeSubpath(); $0.moveTo(85, 41); $0.lineTo(77, 46)
                $0.lineTo(87, 45); $0.closeSubpath(); $0.moveTo(88, 50); $0.lineTo(75, 55); $0.lineTo(86, 55)
                $0.closeSubpath(); $0.moveTo(10, 60); $0.lineTo(22, 63); $0.lineTo(8, 65); $0.closeSubpath()
                $0.moveTo(90, 60); $0.lineTo(78, 63); $0.lineTo(92, 65); $0.closeSubpath()
            }
        case .horned:
            path(shadow) {
                $0.moveTo(15, 38); $0.quadraticTo(12, 30, 12, 12); $0.quadraticTo(13, 8, 18, 14); $0.lineTo(32, 22)
                $0.quadraticTo(21, 23, 15, 38)
            }
            path(shadow) {
                $0.moveTo(85, 38); $0.quadraticTo(88, 30, 88, 12); $0.quadraticTo(87, 8, 82, 14); $0.lineTo(68, 22)
                $0.quadraticTo(79, 23, 85, 38)
            }
            path(nil, belly, 2) { $0.moveTo(16, 17); $0.lineTo(22, 21); $0.moveTo(84, 17); $0.lineTo(78, 21) }
            path(shadow, nil) {
                $0.moveTo(41, 30); $0.lineTo(50, 39); $0.lineTo(59, 30); $0.quadraticTo(50, 34, 41, 30)
                $0.closeSubpath()
            }
            oval(14, 63, 2.9, 2.9, belly)
            oval(86, 63, 2.9, 2.9, belly)
        case .starry:
            path(Color(hex: 0xFFCF59), ink, 1.4) {
                $0.moveTo(50, 28); $0.lineTo(52.1, 32.2); $0.lineTo(56.7, 32.8); $0.lineTo(53.3, 36.1)
                $0.lineTo(54.1, 40.7); $0.lineTo(50, 38.5); $0.lineTo(45.9, 40.7); $0.lineTo(46.7, 36.1)
                $0.lineTo(43.3, 32.8); $0.lineTo(47.9, 32.2); $0.closeSubpath()
            }
            path(Color(hex: 0xFFFDF0), nil) {
                $0.moveTo(16, 43.5); $0.lineTo(17.3, 46.2); $0.lineTo(20.3, 46.6); $0.lineTo(18.1, 48.7)
                $0.lineTo(18.6, 51.6); $0.lineTo(16, 50.3); $0.lineTo(13.4, 51.6); $0.lineTo(13.9, 48.7)
                $0.lineTo(11.7, 46.6); $0.lineTo(14.7, 46.2); $0.closeSubpath()
            }
            path(Color(hex: 0xFFFDF0), nil) {
                $0.moveTo(84, 43.5); $0.lineTo(85.3, 46.2); $0.lineTo(88.3, 46.6); $0.lineTo(86.1, 48.7)
                $0.lineTo(86.6, 51.6); $0.lineTo(84, 50.3); $0.lineTo(81.4, 51.6); $0.lineTo(81.9, 48.7)
                $0.lineTo(79.7, 46.6); $0.lineTo(82.7, 46.2); $0.closeSubpath()
            }
            path(Color(hex: 0xFFCF59), nil) {
                $0.moveTo(15, 57.7); $0.lineTo(16.9, 61.5); $0.lineTo(21, 62.1); $0.lineTo(18, 65)
                $0.lineTo(18.7, 69.1); $0.lineTo(15, 67.2); $0.lineTo(11.3, 69.1); $0.lineTo(12, 65)
                $0.lineTo(9, 62.1); $0.lineTo(13.1, 61.5); $0.closeSubpath()
            }
            path(Color(hex: 0xFFCF59), nil) {
                $0.moveTo(85, 57.7); $0.lineTo(86.9, 61.5); $0.lineTo(91, 62.1); $0.lineTo(88, 65)
                $0.lineTo(88.7, 69.1); $0.lineTo(85, 67.2); $0.lineTo(81.3, 69.1); $0.lineTo(82, 65)
                $0.lineTo(79, 62.1); $0.lineTo(83.1, 61.5); $0.closeSubpath()
            }
            oval(30, 65, 2, 2, belly)
            oval(70, 65, 2, 2, belly)
        default: break
        }
    }

    private mutating func cheeks() {
        path(nil, Color(hex: 0xF68177), 5.3) { $0.moveTo(24, 51); $0.lineTo(30, 51); $0.moveTo(70, 51); $0.lineTo(76, 51) }
        path(nil, Color(hex: 0xFFC2AA), 1.15) {
            $0.moveTo(24, 51); $0.lineTo(25, 50); $0.moveTo(28, 51); $0.lineTo(29, 50); $0.moveTo(70, 51)
            $0.lineTo(71, 50); $0.moveTo(74, 51); $0.lineTo(75, 50)
        }
    }

    private mutating func mood() {
        switch look[.mood] {
        case .happy:
            oval(29, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            oval(29, 36.5, 6.4, 7.6, ink)
            oval(27.2, 33.5, 2.15, 2.15, .white)
            oval(71, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            oval(71, 36.5, 6.4, 7.6, ink)
            oval(69.2, 33.5, 2.15, 2.15, .white)
            path(nil, ink, 2.9) { $0.moveTo(41, 49); $0.quadraticTo(50, 57, 59, 49) }
        case .grin:
            path(nil, ink, 4) { $0.moveTo(21, 37); $0.quadraticTo(29, 25, 37, 37) }
            path(nil, ink, 4) { $0.moveTo(63, 37); $0.quadraticTo(71, 25, 79, 37) }
            path(Color(hex: 0x402F3C), ink, 2) {
                $0.moveTo(41, 48); $0.quadraticTo(50, 51, 59, 48); $0.cubicTo(57, 60, 43, 60, 41, 48)
                $0.closeSubpath()
            }
            path(Color(hex: 0xF67968), nil) {
                $0.moveTo(45, 54); $0.quadraticTo(50, 51, 55, 54); $0.quadraticTo(50, 59, 45, 54); $0.closeSubpath()
            }
        case .sleepy:
            path(nil, ink, 4) { $0.moveTo(21, 37); $0.quadraticTo(29, 46, 37, 37) }
            path(nil, ink, 4) { $0.moveTo(63, 37); $0.quadraticTo(71, 46, 79, 37) }
            path(nil, ink, 2.8) { $0.moveTo(45, 50); $0.quadraticTo(50, 54, 55, 50) }
        case .wink:
            path(nil, ink, 4) { $0.moveTo(21, 37); $0.quadraticTo(29, 25, 37, 37) }
            oval(71, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            oval(70, 36.5, 6.4, 7.6, ink)
            oval(68.2, 33.5, 2.15, 2.15, .white)
            path(nil, ink, 2.9) { $0.moveTo(42, 50); $0.quadraticTo(49, 56, 58, 48) }
        case .curious:
            oval(29, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            oval(30.5, 35.5, 7, 8, ink)
            oval(28.7, 32.5, 2.15, 2.15, .white)
            oval(71, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            oval(74, 35.5, 5, 6, ink)
            oval(72.2, 32.5, 2.15, 2.15, .white)
            path(nil, ink, 2.7) { $0.moveTo(45, 51); $0.quadraticTo(50, 49, 54, 51) }
            path(nil, ink, 2.6) { $0.moveTo(63, 23); $0.quadraticTo(70, 18, 76, 22) }
        case .grumpy:
            oval(29, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            oval(30, 38.5, 5, 6, ink)
            oval(28.2, 35.5, 2.15, 2.15, .white)
            oval(71, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            oval(70, 38.5, 5, 6, ink)
            oval(68.2, 35.5, 2.15, 2.15, .white)
            path(skin, nil) {
                $0.moveTo(18, 30); $0.quadraticTo(23, 17, 40, 27); $0.lineTo(41, 34); $0.closeSubpath()
                $0.moveTo(82, 30); $0.quadraticTo(77, 17, 60, 27); $0.lineTo(59, 34); $0.closeSubpath()
            }
            path(nil, ink, 3.5) { $0.moveTo(18, 28); $0.lineTo(40, 34); $0.moveTo(82, 28); $0.lineTo(60, 34) }
            path(nil, ink, 2.8) { $0.moveTo(43, 53); $0.quadraticTo(50, 47, 57, 53) }
        case .surprise:
            oval(29, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            oval(29, 36.5, 4.2, 5.1, ink)
            oval(27.2, 33.5, 2.15, 2.15, .white)
            oval(71, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            oval(71, 36.5, 4.2, 5.1, ink)
            oval(69.2, 33.5, 2.15, 2.15, .white)
            oval(50, 51, 4.2, 5.2, Color(hex: 0x402F3C), ink)
            path(nil, Color(hex: 0xF67968), 1.9) { $0.moveTo(49, 53); $0.lineTo(51, 53) }
        case .love:
            oval(29, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            path(Color(hex: 0xE74969), nil) {
                $0.moveTo(29, 43); $0.cubicTo(11, 32, 25, 25, 29, 33); $0.cubicTo(33, 25, 47, 32, 29, 43)
                $0.closeSubpath()
            }
            oval(71, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            path(Color(hex: 0xE74969), nil) {
                $0.moveTo(71, 43); $0.cubicTo(53, 32, 67, 25, 71, 33); $0.cubicTo(75, 25, 89, 32, 71, 43)
                $0.closeSubpath()
            }
            path(nil, ink, 2.7) { $0.moveTo(39, 49); $0.quadraticTo(46, 55, 50, 49); $0.quadraticTo(54, 55, 61, 49) }
        case .cheeky:
            oval(29, 36, 10.75, 10.75, Color(hex: 0xFFFDF0), ink)
            oval(31, 35.5, 6.4, 7.6, ink)
            oval(29.2, 32.5, 2.15, 2.15, .white)
            path(nil, ink, 4) { $0.moveTo(63, 37); $0.quadraticTo(71, 25, 79, 37) }
            path(nil, ink, 2.9) { $0.moveTo(40, 49); $0.quadraticTo(46, 54, 57, 49) }
            path(Color(hex: 0xFA88AC), ink, 1.9) {
                $0.moveTo(48, 52); $0.quadraticTo(51, 65, 58, 54); $0.lineTo(57, 50); $0.closeSubpath()
            }
            path(nil, Color(hex: 0xA4495F), 1.1) { $0.moveTo(52, 52); $0.lineTo(53, 54) }
        default: break
        }
    }

    private mutating func hat() {
        switch look[.hat] {
        case .sprout:
            path(nil, ink, 2.5) { $0.moveTo(48, 28); $0.quadraticTo(54, 18, 55, 10) }
            path(Color(hex: 0x98D84C)) {
                $0.moveTo(52, 19); $0.quadraticTo(34, 20, 30, 7); $0.quadraticTo(46, 4, 52, 19); $0.closeSubpath()
            }
            path(Color(hex: 0x60C68C)) {
                $0.moveTo(54, 14); $0.quadraticTo(62, 1, 76, 5); $0.quadraticTo(68, 18, 54, 14); $0.closeSubpath()
            }
            path(nil, Color(hex: 0xDDF494), 1.6) { $0.moveTo(39, 11); $0.lineTo(47, 15); $0.moveTo(61, 11); $0.lineTo(68, 8) }
        case .daisy:
            path(Color(hex: 0xFFFDF0)) {
                $0.moveTo(70, 12); $0.cubicTo(59, -1, 51, 9, 58, 16); $0.cubicTo(42, 18, 53, 31, 61, 26)
                $0.cubicTo(61, 40, 76, 35, 74, 26); $0.cubicTo(86, 35, 92, 20, 80, 17)
                $0.cubicTo(89, 5, 74, 1, 70, 12); $0.closeSubpath()
            }
            oval(69, 20, 6, 6, Color(hex: 0xFFCF59), ink, 1.9)
            oval(67, 18, 1.8, 1.8, Color(hex: 0xFFFDF0))
        case .beanie:
            path(Color(hex: 0xF67968)) { $0.moveTo(23, 22); $0.cubicTo(26, 1, 63, 0, 70, 20); $0.closeSubpath() }
            path(nil, Color(hex: 0xA4495F), 2.7) {
                $0.moveTo(37, 18); $0.quadraticTo(38, 10, 45, 7); $0.moveTo(56, 7); $0.quadraticTo(61, 10, 62, 18)
            }
            oval(46, 6, 4.3, 4.3, Color(hex: 0xFFF0BE), ink)
            path(Color(hex: 0xFFA657)) {
                $0.moveTo(21, 19); $0.quadraticTo(46, 14, 73, 19); $0.lineTo(73, 25); $0.quadraticTo(49, 21, 20, 25)
                $0.closeSubpath()
            }
            path(nil, Color(hex: 0xFFDD9D), 1.4) {
                $0.moveTo(29, 20); $0.lineTo(29, 23); $0.moveTo(38, 19); $0.lineTo(38, 22); $0.moveTo(47, 19)
                $0.lineTo(47, 22); $0.moveTo(56, 19); $0.lineTo(56, 22); $0.moveTo(65, 20); $0.lineTo(65, 23)
            }
        case .headphones:
            path(nil, ink, 6) { $0.moveTo(10, 44); $0.cubicTo(8, -5, 92, -5, 90, 44) }
            path(nil, Color(hex: 0xFFA657)) { $0.moveTo(10, 44); $0.cubicTo(8, -5, 92, -5, 90, 44) }
            box(4, 34, 12, 23, 6, Color(hex: 0xFFA657))
            box(84, 34, 12, 23, 6, Color(hex: 0xFFA657))
            path(nil, Color(hex: 0xFFE4AF), 2.5) { $0.moveTo(9, 40); $0.lineTo(9, 48); $0.moveTo(91, 40); $0.lineTo(91, 48) }
        case .cap:
            path(Color(hex: 0x648BDB)) {
                $0.moveTo(24, 22); $0.quadraticTo(26, 2, 50, 6); $0.quadraticTo(71, 6, 74, 24); $0.closeSubpath()
            }
            path(nil, Color(hex: 0xACCDFB), 1.7) { $0.moveTo(50, 7); $0.quadraticTo(58, 9, 60, 21) }
            oval(50, 6, 2.6, 2.6, Color(hex: 0xACCDFB), ink, 1.8)
            path(Color(hex: 0xACCDFB)) {
                $0.moveTo(47, 22); $0.quadraticTo(68, 17, 87, 23); $0.quadraticTo(91, 28, 71, 26); $0.lineTo(47, 24)
                $0.closeSubpath()
            }
            path(Color(hex: 0xFFFDF0), nil) {
                $0.moveTo(40, 10.5); $0.lineTo(41.3, 13.2); $0.lineTo(44.3, 13.6); $0.lineTo(42.1, 15.7)
                $0.lineTo(42.6, 18.6); $0.lineTo(40, 17.3); $0.lineTo(37.4, 18.6); $0.lineTo(37.9, 15.7)
                $0.lineTo(35.7, 13.6); $0.lineTo(38.7, 13.2); $0.closeSubpath()
            }
        case .ribbon:
            path(Color(hex: 0xFA88AC)) {
                $0.moveTo(70, 15); $0.cubicTo(49, -4, 42, 27, 66, 22); $0.cubicTo(83, 43, 101, 12, 77, 15)
                $0.closeSubpath()
            }
            path(nil, Color(hex: 0xA4495F), 2.4) { $0.moveTo(59, 14); $0.lineTo(67, 18); $0.moveTo(78, 23); $0.lineTo(84, 22) }
            oval(72, 19, 5.2, 5.2, Color(hex: 0xFFCF59), ink)
            oval(71, 17.5, 1.3, 1.3, Color(hex: 0xFFFDF0))
        case .straw:
            path(Color(hex: 0xFFCF59)) {
                $0.moveTo(25, 22); $0.lineTo(33, 10); $0.quadraticTo(48, 1, 65, 10); $0.lineTo(75, 22)
                $0.closeSubpath()
            }
            path(nil, Color(hex: 0xF67968), 4.6) { $0.moveTo(29, 18); $0.quadraticTo(48, 12, 70, 18) }
            path(Color(hex: 0xFFE997)) {
                $0.moveTo(14, 25); $0.quadraticTo(13, 17, 48, 17); $0.quadraticTo(87, 17, 86, 25)
                $0.quadraticTo(51, 22, 14, 25); $0.closeSubpath()
            }
            path(nil, Color(hex: 0xFFA657), 1.6) { $0.moveTo(37, 11); $0.lineTo(41, 10); $0.moveTo(55, 11); $0.lineTo(59, 12) }
        case .mushroom:
            path(Color(hex: 0xEA655D)) {
                $0.moveTo(16, 23); $0.cubicTo(17, 11, 32, 3, 50, 3); $0.cubicTo(67, 3, 83, 12, 84, 23)
                $0.quadraticTo(51, 16, 16, 23); $0.closeSubpath()
            }
            oval(34, 13, 5.2, 4.3, Color(hex: 0xFFFDF0))
            oval(57, 9, 4.6, 3.7, Color(hex: 0xFFFDF0))
            oval(70, 16, 3.2, 3.2, Color(hex: 0xFFFDF0))
            path(Color(hex: 0xFFE2BA), ink, 1.8) {
                $0.moveTo(16, 22); $0.quadraticTo(50, 15, 84, 22); $0.quadraticTo(77, 26, 50, 25)
                $0.quadraticTo(23, 26, 16, 22); $0.closeSubpath()
            }
        case .beret:
            path(nil, ink, 4.2) { $0.moveTo(37, 9); $0.lineTo(34, 4) }
            path(Color(hex: 0xDF6075)) {
                $0.moveTo(20, 24); $0.cubicTo(-2, 12, 57, -4, 72, 14); $0.quadraticTo(79, 20, 69, 22)
                $0.quadraticTo(48, 17, 20, 24); $0.closeSubpath()
            }
            path(nil, Color(hex: 0xFA88AC), 2.5) { $0.moveTo(25, 15); $0.lineTo(34, 12) }
            path(nil, Color(hex: 0xA4495F), 3) { $0.moveTo(23, 24); $0.quadraticTo(42, 18, 66, 21) }
        case .wizard:
            path(Color(hex: 0x7156AB)) {
                $0.moveTo(29, 22); $0.quadraticTo(40, 2, 59, 3); $0.quadraticTo(65, 4, 70, 9); $0.lineTo(56, 10)
                $0.lineTo(67, 22); $0.closeSubpath()
            }
            path(Color(hex: 0xAB94DE)) {
                $0.moveTo(14, 24); $0.quadraticTo(17, 18, 47, 17); $0.quadraticTo(76, 16, 81, 23)
                $0.quadraticTo(43, 25, 14, 24); $0.closeSubpath()
            }
            path(Color(hex: 0xFFCF59), nil) {
                $0.moveTo(46, 7.6); $0.lineTo(47.3, 10.2); $0.lineTo(50.2, 10.6); $0.lineTo(48.1, 12.7)
                $0.lineTo(48.6, 15.6); $0.lineTo(46, 14.2); $0.lineTo(43.4, 15.6); $0.lineTo(43.9, 12.7)
                $0.lineTo(41.8, 10.6); $0.lineTo(44.7, 10.2); $0.closeSubpath()
            }
            oval(54, 15, 1.4, 1.4, Color(hex: 0xFFFDF0))
        case .crown:
            path(Color(hex: 0xFFCF59)) {
                $0.moveTo(31, 23); $0.lineTo(27, 8); $0.lineTo(41, 15); $0.lineTo(50, 4); $0.lineTo(59, 15)
                $0.lineTo(73, 8); $0.lineTo(69, 23); $0.quadraticTo(50, 20, 31, 23); $0.closeSubpath()
            }
            path(nil, Color(hex: 0xFFFDF0), 2.5) { $0.moveTo(33, 19); $0.quadraticTo(50, 17, 67, 19) }
            oval(28, 8, 2.6, 2.6, Color(hex: 0xFFA657), ink, 1.7)
            oval(50, 5, 2.8, 2.8, Color(hex: 0xFFA657), ink, 1.7)
            oval(72, 8, 2.6, 2.6, Color(hex: 0xFFA657), ink, 1.7)
            path(Color(hex: 0xF67968), ink, 1.6) {
                $0.moveTo(50, 12); $0.lineTo(54, 17); $0.lineTo(50, 22); $0.lineTo(46, 17); $0.closeSubpath()
            }
        default: break
        }
    }

    private mutating func glasses() {
        switch look[.glasses] {
        case .round:
            path(nil, Color(hex: 0x402F3C), 3.1) {
                $0.moveTo(43, 36); $0.quadraticTo(50, 31, 57, 36); $0.moveTo(15, 36); $0.lineTo(11, 36)
                $0.moveTo(85, 36); $0.lineTo(89, 36)
            }
            oval(29, 36, 14, 14, nil, Color(hex: 0x402F3C), 3)
            oval(71, 36, 14, 14, nil, Color(hex: 0x402F3C), 3)
            path(nil, Color(hex: 0xFFFDF0), 1.7) {
                $0.moveTo(18, 32); $0.quadraticTo(20, 27, 25, 26); $0.moveTo(60, 32); $0.quadraticTo(62, 27, 67, 26)
            }
        case .square:
            path(nil, Color(hex: 0x402F3C), 3.1) {
                $0.moveTo(43, 36); $0.quadraticTo(50, 31, 57, 36); $0.moveTo(15, 36); $0.lineTo(11, 36)
                $0.moveTo(85, 36); $0.lineTo(89, 36)
            }
            box(14, 24, 30, 24, 6, nil, Color(hex: 0x402F3C), 3.4)
            box(56, 24, 30, 24, 6, nil, Color(hex: 0x402F3C), 3.4)
            path(nil, Color(hex: 0xFFFDF0), 1.8) { $0.moveTo(19, 29); $0.lineTo(25, 28); $0.moveTo(61, 29); $0.lineTo(67, 28) }
        case .hearts:
            path(nil, Color(hex: 0x402F3C), 3.1) {
                $0.moveTo(43, 36); $0.quadraticTo(50, 31, 57, 36); $0.moveTo(15, 36); $0.lineTo(11, 36)
                $0.moveTo(85, 36); $0.lineTo(89, 36)
            }
            path(nil, Color(hex: 0xA4495F), 5.1) {
                $0.moveTo(29, 51); $0.cubicTo(-7, 31, 24, 17, 29, 26); $0.cubicTo(35, 17, 64, 31, 29, 51)
                $0.closeSubpath(); $0.moveTo(71, 51); $0.cubicTo(36, 31, 65, 17, 71, 26)
                $0.cubicTo(77, 17, 108, 31, 71, 51); $0.closeSubpath()
            }
            path(nil, Color(hex: 0xFA88AC), 2.7) {
                $0.moveTo(29, 51); $0.cubicTo(-7, 31, 24, 17, 29, 26); $0.cubicTo(35, 17, 64, 31, 29, 51)
                $0.closeSubpath(); $0.moveTo(71, 51); $0.cubicTo(36, 31, 65, 17, 71, 26)
                $0.cubicTo(77, 17, 108, 31, 71, 51); $0.closeSubpath()
            }
        case .goggles:
            path(nil, Color(hex: 0x402F3C), 3.1) {
                $0.moveTo(43, 36); $0.quadraticTo(50, 31, 57, 36); $0.moveTo(15, 36); $0.lineTo(11, 36)
                $0.moveTo(85, 36); $0.lineTo(89, 36)
            }
            box(12, 23, 33, 26, 10, nil, ink, 6)
            box(55, 23, 33, 26, 10, nil, ink, 6)
            box(12, 23, 33, 26, 10, nil, Color(hex: 0x55CDE5), 3)
            box(55, 23, 33, 26, 10, nil, Color(hex: 0x55CDE5), 3)
            path(nil, Color(hex: 0xFFFDF0), 1.7) {
                $0.moveTo(18, 32); $0.quadraticTo(20, 27, 25, 26); $0.moveTo(60, 32); $0.quadraticTo(62, 27, 67, 26)
            }
        case .monocle:
            path(nil, Color(hex: 0x402F3C), 3.5) { $0.moveTo(85, 38); $0.quadraticTo(97, 54, 76, 64) }
            path(nil, Color(hex: 0xFFCF59), 1.9) { $0.moveTo(85, 38); $0.quadraticTo(97, 54, 76, 64) }
            oval(71, 36, 14, 14, nil, Color(hex: 0x402F3C), 5)
            oval(71, 36, 14, 14, nil, Color(hex: 0xFFCF59), 3)
            path(nil, Color(hex: 0xFFFDF0), 2) { $0.moveTo(61, 32); $0.quadraticTo(63, 28, 68, 27) }
        default: break
        }
    }

    private mutating func neckwear() {
        switch look[.neckwear] {
        case .bowtie:
            path(Color(hex: 0xF67968)) {
                $0.moveTo(50, 63); $0.cubicTo(27, 47, 27, 78, 50, 68); $0.cubicTo(73, 78, 73, 47, 50, 63)
                $0.closeSubpath()
            }
            path(nil, Color(hex: 0xA4495F), 1.9) { $0.moveTo(39, 63); $0.lineTo(45, 65); $0.moveTo(55, 65); $0.lineTo(61, 63) }
            oval(50, 65, 4.4, 4.4, Color(hex: 0xFFCF59), ink, 1.7)
        case .scarf:
            path(Color(hex: 0xFFA657)) {
                $0.moveTo(58, 62); $0.quadraticTo(70, 64, 77, 73); $0.lineTo(65, 76); $0.lineTo(54, 65)
                $0.closeSubpath()
            }
            path(nil, Color(hex: 0xFFF1AB), 2.5) { $0.moveTo(65, 68); $0.lineTo(70, 66); $0.moveTo(69, 72); $0.lineTo(73, 70) }
            path(Color(hex: 0xF67968)) {
                $0.moveTo(30, 58); $0.quadraticTo(50, 64, 70, 58); $0.lineTo(69, 65); $0.quadraticTo(50, 72, 31, 65)
                $0.closeSubpath()
            }
            path(nil, Color(hex: 0xFFE59B), 2) { $0.moveTo(37, 63); $0.lineTo(46, 65); $0.moveTo(59, 64); $0.lineTo(64, 63) }
        case .bell:
            path(nil, Color(hex: 0x26827C), 3) { $0.moveTo(32, 59); $0.quadraticTo(50, 70, 68, 59) }
            oval(50, 68, 6.8, 6.8, Color(hex: 0xFFCF59), ink)
            oval(48, 66, 1.8, 1.8, Color(hex: 0xFFFDF0))
            path(nil, ink, 1.6) { $0.moveTo(48, 70); $0.lineTo(52, 70); $0.moveTo(50, 71); $0.lineTo(50, 74) }
        case .pearls:
            oval(32, 60, 3.5, 3.5, Color(hex: 0xFFFDF0), ink, 1.4)
            oval(38, 63, 3.5, 3.5, Color(hex: 0xFFFDF0), ink, 1.4)
            oval(44, 65, 3.5, 3.5, Color(hex: 0xFFFDF0), ink, 1.4)
            oval(50, 66, 3.5, 3.5, Color(hex: 0xFFFDF0), ink, 1.4)
            oval(56, 65, 3.5, 3.5, Color(hex: 0xFFFDF0), ink, 1.4)
            oval(62, 63, 3.5, 3.5, Color(hex: 0xFFFDF0), ink, 1.4)
            oval(68, 60, 3.5, 3.5, Color(hex: 0xFFFDF0), ink, 1.4)
            oval(50, 67, 4.9, 4.9, Color(hex: 0xFA88AC), ink, 1.6)
            oval(49, 65, 1.6, 1.6, Color(hex: 0xFFFDF0))
        case .bandana:
            path(Color(hex: 0x648BDB)) {
                $0.moveTo(30, 58); $0.quadraticTo(50, 64, 70, 58); $0.lineTo(63, 67); $0.lineTo(50, 75)
                $0.lineTo(37, 67); $0.closeSubpath()
            }
            path(nil, Color(hex: 0xACCDFB), 2) { $0.moveTo(40, 64); $0.lineTo(50, 71); $0.lineTo(60, 64) }
            path(Color(hex: 0xFFFDF0), nil) {
                $0.moveTo(50, 61.7); $0.lineTo(51, 63.7); $0.lineTo(53.1, 64); $0.lineTo(51.6, 65.5)
                $0.lineTo(51.9, 67.7); $0.lineTo(50, 66.7); $0.lineTo(48.1, 67.7); $0.lineTo(48.4, 65.5)
                $0.lineTo(46.9, 64); $0.lineTo(49, 63.7); $0.closeSubpath()
            }
        default: break
        }
    }
}
