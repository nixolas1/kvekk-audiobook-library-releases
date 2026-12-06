import SwiftUI

/// Native artwork shared by library, details and discovery. URLSession's cache handles repeat visits.
struct BookArtwork: View {
    let title: String
    let coverURL: String?
    var sourceID: String? = nil
    var bookID: String? = nil
    var elevated = false
    @Environment(\.userCovers) private var covers
    var preservesAspect = true
    @State private var image: UIImage?
    var body: some View {
        let localURL = bookID.flatMap { covers?.coverURL(bookID: $0) }
        Group {
            if let image {
                if preservesAspect { Image(uiImage: image).resizable().scaledToFit() }
                else { Image(uiImage: image).resizable().scaledToFill() }
            } else { BookCover(title: title, elevated: elevated) }
        }
        .clipShape(RoundedRectangle(cornerRadius: elevated ? 10 : preservesAspect ? 8 : 5))
        .shadow(color: .black.opacity(elevated ? 0.25 : 0), radius: elevated ? 12 : 0).accessibilityHidden(true)
        .task(id: localURL?.absoluteString ?? coverURL) {
            image = nil
            if localURL != nil, let bookID {
                let loaded = await covers?.image(bookID: bookID)
                guard !Task.isCancelled else { return }; image = loaded
                return
            }
            guard let address = BookArtworkLoader.address(coverURL) else { return }
            do {
                let loaded = try await BookArtworkLoader.shared.image(for: address)
                try Task.checkCancellation(); image = loaded.image
            } catch { }
        }
    }
}
