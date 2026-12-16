import SwiftUI

/// The adjacent title provides the accessible name. All marks reserve the
/// same column, including community sources without bundled artwork.
struct SourceMark: View {
    let id: String
    var size: CGFloat = 28
    private var asset: String? {
        switch SourceOrder.canonical(id) {
        case "audible": "SourceLogoAudible"
        case "audiobookbay": "SourceLogoAudiobookbay"
        case "no.deichman.libby": "SourceLogoLibby"
        case "org.archive.librivox", "org.librivox.official": "SourceLogoLibrivox"
        case "org.openlibrary.metadata": "SourceLogoOpenlibrary"
        case "goodreads": "SourceLogoGoodreads"
        case "downpour": "SourceLogoDownpour"
        case "kobo": "SourceLogoKobo"
        default: nil
        }
    }

    var body: some View {
        Group {
            if let asset {
                Image(asset).resizable().scaledToFit().clipShape(RoundedRectangle(cornerRadius: size / 5))
            } else if id == "librofm" {
                Text("L").font(.system(size: size * 0.85, weight: .black))
            } else if id == "soulseek" {
                // The same peer-node mark used on Android.
                Canvas { context, bounds in
                    let unit = bounds.width / 24
                    let points = [CGPoint(x: 4.5, y: 11.5), CGPoint(x: 19, y: 5),
                                  CGPoint(x: 11.5, y: 13.5), CGPoint(x: 16.5, y: 19.5)]
                    context.scaleBy(x: unit, y: unit)
                    var path = Path()
                    path.addLines([points[0], points[1], points[2], points[0]])
                    path.move(to: points[2])
                    path.addLine(to: points[3])
                    context.stroke(path, with: .foreground, style: StrokeStyle(lineWidth: 1.8, lineCap: .round, lineJoin: .round))
                    for point in points {
                        context.fill(Path(ellipseIn: CGRect(x: point.x - 2.1, y: point.y - 2.1, width: 4.2, height: 4.2)), with: .foreground)
                    }
                }.foregroundStyle(.tint)
            } else {
                Image(systemName: id == "audiobookshelf" ? "server.rack" : id == "librarything" ? "books.vertical" : "puzzlepiece.extension")
                    .foregroundStyle(.secondary)
            }
        }.frame(width: size, height: size).accessibilityHidden(true)
    }
}

/// Accepting terms applies to this source only. Onboarding may stage its own
/// choices without changing search eligibility until the listener continues.
struct SourceSelectionToggle: View {
    let source: SourcePackage
    let catalog: SourceCatalog
    let title: String
    @Binding var enabled: Bool
    @State private var showingTerms = false

    var body: some View {
        Toggle(title, isOn: Binding(get: { enabled }, set: { value in
            if value && catalog.needsTerms(source.id) { showingTerms = true }
            else { enabled = value }
        }))
        .accessibilityIdentifier("source-enabled-" + source.id)
        .alert("Before you turn on " + source.name, isPresented: $showingTerms) {
            Button("I agree") { catalog.acceptTerms(source.id); enabled = true }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Only download books you own or have permission to use. Kvekk does not host or check shared files. When you connect directly to peers, they can see your network address.")
        }
    }
}
