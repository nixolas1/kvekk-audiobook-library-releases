import SwiftUI

struct FrogGameView: View {
    private let portrait: FrogPortrait?

    init(avatar: FrogAvatar = .original) {
        portrait = avatar == .original ? nil : FrogPortrait(avatar)
    }
    @State private var game=FrogGameState()
    @State private var visible=false
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.colorScheme) private var scheme
    @Environment(\.listenerPalette) private var palette
    private var running:Bool { visible && scenePhase == .active && game.status == .running }
    var body: some View {
        VStack(spacing:0) {
            HStack { Text("\(game.score) points").font(.headline).monospacedDigit(); Spacer(); if game.status == .running { Button("Pause",systemImage:"pause") { game.pause() } }; Button("Close") { dismiss() } }.padding(24)
            GeometryReader { geometry in
                Canvas { context,size in draw(&context,size:size) }
                    .background(palette.background)
                    .contentShape(Rectangle())
                    .gesture(DragGesture(minimumDistance:0).onChanged { _ in if !pressed { pressed=true; game.press() } }.onEnded { _ in pressed=false; game.release() })
                    .accessibilityElement(children:.ignore).accessibilityLabel("Woodland jumping arena").accessibilityValue("\(game.score) points. \(hint)")
                    .accessibilityAddTraits(.isButton)
                    .accessibilityAction { game.accessibleHop(high:false) }
                    .accessibilityAction(named:"High jump") { game.accessibleHop(high:true) }
                    .overlay(alignment:.top) {
                        if game.status != .running {
                            VStack(spacing: 16) {
                                Text(hint).font(.headline).foregroundStyle(palette.onSurface)
                                Text("Tap to hop. Hold for a higher jump. Stay low beneath flying obstacles and catch flies for points.")
                                    .font(.subheadline).foregroundStyle(palette.onSurfaceVariant).multilineTextAlignment(.center)
                                Button(game.status == .paused ? "Resume" : game.status == .ended ? "Try again" : "Start") {
                                    game.accessibleHop(high: false)
                                }.listenerProminent()
                            }.padding(24).frame(maxWidth: 440)
                                .background(palette.surface, in: RoundedRectangle(cornerRadius: 16)).padding(24)
                        }
                    }
            }
        }.background(palette.background).onAppear { visible=true }.onDisappear { visible=false; game.pause() }
            .onChange(of:scenePhase) { _, phase in if phase != .active { game.pause(); pressed=false } }
            .task(id:running) {
                guard running else { return }; var previous=ContinuousClock.now
                while !Task.isCancelled && running {
                    try? await Task.sleep(for:.milliseconds(16))
                    guard !Task.isCancelled && running else { break }
                    let now=ContinuousClock.now, elapsed=previous.duration(to:now); previous=now
                    game.advance(Double(elapsed.components.seconds)+Double(elapsed.components.attoseconds)/1e18,motion:!reduceMotion)
                }
            }
    }
    @State private var pressed=false
    private var hint:String { switch game.status { case .ready:return "A little woodland adventure"; case .running:return ""; case .paused:return "Paused"; case .ended:return "A good hop. Try another?" } }
    private func draw(_ context:inout GraphicsContext,size:CGSize) {
        let width=size.width, ground=size.height*0.76, unit=min(size.height,width)
        let travel=reduceMotion ? 0 : game.distance*0.06
        for motif in -1...2 { for index in 0..<5 { let x=(Double(motif)*1.6+Double(index)*0.33-travel.truncatingRemainder(dividingBy:1.6))*width; let height=unit*(0.24+Double(index%3)*0.025); context.fill(Path(roundedRect:CGRect(x:x,y:ground-height,width:width*0.09,height:height),cornerRadius:width*0.04),with:.color(Color(hex:scheme == .dark ? 0x405541 : 0xA4B18A).opacity(0.6))); context.fill(Path(CGRect(x:x+width*0.04,y:ground-height*0.3,width:width*0.013,height:height*0.3)),with:.color(Color(hex:0x79513D).opacity(0.5))) } }
        context.fill(Path(CGRect(x:0,y:ground,width:width,height:size.height-ground)),with:.color(Color(hex:scheme == .dark ? 0x4A3E2B : 0xDECAA4)))
        let offset=reduceMotion ? 0 : (game.distance*width).truncatingRemainder(dividingBy:width*0.45)
        for index in -3...10 { let x=Double(index)*width*0.15-offset; context.fill(Path(ellipseIn:CGRect(x:x,y:ground+18+Double(index%3)*9,width:5,height:3)),with:.color(Color(hex:0x7D966B))) }
        for obstacle in game.obstacles {
            let rect=CGRect(x:obstacle.x*width,y:ground-(obstacle.bottom+obstacle.height)*unit,width:obstacle.width*width,height:obstacle.height*unit)
            switch obstacle.kind {
            case .log: context.fill(Path(roundedRect:rect,cornerRadius:5),with:.color(Color(hex:0x79513D))); context.stroke(Path(ellipseIn:CGRect(x:rect.maxX-7,y:rect.minY,width:7,height:rect.height)),with:.color(Color(hex:0xD6AB69)),lineWidth:2)
            case .mushroom: context.fill(Path(roundedRect:CGRect(x:rect.midX-3,y:rect.midY,width:6,height:rect.height/2),cornerRadius:2),with:.color(Color(hex:0xFFF8EF))); context.fill(Path(ellipseIn:CGRect(x:rect.minX,y:rect.minY,width:rect.width,height:rect.height*0.7)),with:.color(Color(hex:0xB86B46)))
            case .flying: context.fill(Path(roundedRect: rect, cornerRadius: 5), with: .color(Color(hex: 0xD6AB69))); context.draw(Text(Image(systemName:"bird.fill")).font(.system(size:rect.height)).foregroundStyle(Color(hex:0x79513D)),in:rect)
            default:
                context.fill(Path(roundedRect:rect,cornerRadius:3),with:.color(Color(hex:obstacle.kind == .bookCover ? 0x6B6147 : 0xD6AB69)))
                if obstacle.kind == .logo { context.draw(context.resolve(Image("KvekkMark")),in:rect.insetBy(dx:2,dy:2)) }
                else if obstacle.kind == .sourceIcon {
                    let names=["SourceLogoLibby","SourceLogoAudible","SourceLogoLibrivox","SourceLogoGoodreads","SourceLogoOpenlibrary","SourceLogoAudiobookbay"]
                    context.draw(context.resolve(Image(names[(obstacle.variant / FrogGameState.Hazard.allCases.count) % names.count])),in:rect.insetBy(dx:2,dy:2))
                } else if obstacle.kind == .bookCover {
                    let cover=rect.insetBy(dx:2,dy:2)
                    context.fill(Path(cover),with:.color(Color(hex:obstacle.variant % 2 == 0 ? 0x7D966B : 0xB86B46)))
                    context.fill(Path(ellipseIn:CGRect(x:cover.maxX-cover.width*0.4,y:cover.minY+cover.height*0.1,width:cover.width*0.25,height:cover.width*0.25)),with:.color(Color(hex:0xFFF8EF)))
                    var hills=Path(); hills.move(to:CGPoint(x:cover.minX,y:cover.maxY)); hills.addLine(to:CGPoint(x:cover.minX+cover.width*0.35,y:cover.minY+cover.height*0.4)); hills.addLine(to:CGPoint(x:cover.minX+cover.width*0.6,y:cover.minY+cover.height*0.7)); hills.addLine(to:CGPoint(x:cover.maxX,y:cover.minY+cover.height*0.5)); hills.addLine(to:CGPoint(x:cover.maxX,y:cover.maxY)); hills.closeSubpath(); context.fill(hills,with:.color(Color(hex:0x79513D)))
                } else { let symbol=obstacle.kind == .playerIcon ? (obstacle.variant % 2 == 0 ? "play.fill" : "pause.fill") : obstacle.kind == .book ? "book.closed.fill" : "headphones"; context.draw(Text(Image(systemName:symbol)).font(.system(size:max(8,rect.height-5))).foregroundStyle(Color(hex:0x38281F)),at:CGPoint(x:rect.midX,y:rect.midY)) }
            }
        }
        for fly in game.flies where !fly.caught {
            let point=CGPoint(x:fly.x*width,y:ground-game.flyHeight(fly,motion:!reduceMotion)*unit), buzz=reduceMotion ? 0.0 : sin(game.elapsed*75)*3
            context.fill(Path(ellipseIn:CGRect(x:point.x-5,y:point.y-3,width:10,height:7)),with:.color(Color(hex:0x38281F)))
            for direction in [-1.0,1] { context.fill(Path(ellipseIn:CGRect(x:point.x+direction*4-3,y:point.y-8-buzz,width:7,height:6)),with:.color(Color(hex:0xFFF8EF))) }
        }
        let frog=CGPoint(x:width*0.195,y:ground-game.height*unit)
        let portraitWidth = min(width * 0.11, unit * 0.155)
        if game.score>=100 { context.draw(context.resolve(Image("KvekkMark")),in:CGRect(x:width*0.15,y:frog.y-unit*0.12,width:width*0.09,height:unit*0.12)) }
        else if let portrait { portrait.draw(in: &context, feet: frog, width: portraitWidth) }
        else { var body = context; body.translateBy(x: frog.x, y: frog.y); body.scaleBy(x: 0.6, y: 1); WoodlandDrawing.frog(&body, at: .zero, width: width * 0.15, color: Color(hex: 0x7D966B)) }
        if let capture = game.capture {
            var tongue = Path()
            let mouth = portrait != nil && game.score < 100
                ? CGPoint(x: frog.x, y: frog.y - portraitWidth * 0.28)
                : CGPoint(x: frog.x + width * 0.035, y: frog.y - unit * 0.06)
            tongue.move(to: mouth)
            let amount = reduceMotion ? 1 : sin((1 - capture.remaining / 0.2) * .pi)
            tongue.addLine(to: CGPoint(x: frog.x + (capture.x * width - frog.x) * amount,
                                      y: frog.y + (ground - capture.height * unit - frog.y) * amount))
            context.stroke(tongue, with: .color(Color(hex: 0xB86B46)), style: StrokeStyle(lineWidth: 3, lineCap: .round))
        }
    }
}
