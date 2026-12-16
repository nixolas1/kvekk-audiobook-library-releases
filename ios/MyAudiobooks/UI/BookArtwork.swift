import SwiftUI

/// Native artwork shared by library, details and discovery. URLSession's cache handles repeat visits.
struct BookArtwork: View {
    let title: String
    let coverURL: String?
    var sourceID: String? = nil
    var bookID: String? = nil
    var elevated = false
    @Environment(\.userCovers) private var covers
    @Environment(\.audiobookshelf) private var audiobookshelf
    var preservesAspect = true
    var compactPlaceholder = false
    @State private var image: UIImage?
    var body: some View {
        let localURL = bookID.flatMap { covers?.coverURL(bookID: $0) }
        let serverCover = sourceID == "audiobookshelf" && localURL == nil
            ? bookID.flatMap { audiobookshelf?.cachedCover(bookID: $0) } : nil
        Group {
            if let image {
                if preservesAspect { Image(uiImage: image).resizable().scaledToFit() }
                else { Image(uiImage: image).resizable().scaledToFill() }
            } else if compactPlaceholder { CompactBookPlaceholder() }
            else { BookCover(title: title, elevated: elevated) }
        }
        .clipShape(RoundedRectangle(cornerRadius: elevated ? 10 : preservesAspect ? 8 : 5))
        .shadow(color: .black.opacity(elevated ? 0.25 : 0), radius: elevated ? 12 : 0).accessibilityHidden(true)
        .task(id: localURL?.absoluteString ?? serverCover?.absoluteString ?? coverURL) {
            image = nil
            if localURL != nil, let bookID {
                let loaded = await covers?.image(bookID: bookID)
                guard !Task.isCancelled else { return }; image = loaded
                return
            }
            if let serverCover {
                let loaded = await Task.detached(priority: .userInitiated) {
                    UIImage(contentsOfFile: serverCover.path)
                }.value
                guard !Task.isCancelled else { return }
                if let loaded { image = loaded; return }
            }
            #if DEBUG
            if SourceFixturePolicy.isolatedSources { return }
            #endif
            guard let address = BookArtworkLoader.address(coverURL) else { return }
            do {
                let loaded = try await BookArtworkLoader.shared.image(for: address)
                try Task.checkCancellation(); image = loaded.image
            } catch { }
        }
    }
}

/// Use only for a small tile next to the full title.
struct CompactBookPlaceholder: View {
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        RoundedRectangle(cornerRadius: 5)
            .fill(palette.primaryContainer)
            .overlay { Image(systemName: "book.closed").font(.title3).foregroundStyle(palette.primary) }
            .accessibilityHidden(true)
    }
}
