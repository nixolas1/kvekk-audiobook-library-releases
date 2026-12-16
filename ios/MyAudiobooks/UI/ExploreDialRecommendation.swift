import SwiftUI

struct ExploreRecommendationFacts {
    let narrators: [String]
    let moreNarrators: Bool
    let tags: [String]
    let ratings: [String]
    let release: String?

    init(_ book: SourceBook, metadataOnly: Bool, today: ReleaseDay = .today()) {
        let names = (book.narrator ?? "").replacingOccurrences(of: #"\s+(?:and|&)\s+"#, with: ",",
                                                               options: [.regularExpression, .caseInsensitive])
            .components(separatedBy: CharacterSet(charactersIn: ",;"))
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        narrators = Array(names.prefix(3))
        moreNarrators = names.count > 3
        var seen = Set<String>()
        tags = Array(book.tags.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { $0.count >= 3 && !$0.allSatisfy(\.isNumber) && seen.insert($0.lowercased()).inserted }.prefix(4))
        func rating(_ name: String, _ value: Double?, _ count: Int?) -> String? {
            guard let value, value.isFinite, (0...5).contains(value) else { return nil }
            let sample: String
            if let count, count > 0 {
                let volume = count >= 1_000 ? String(format: "%.1fk", Double(count) / 1_000).replacingOccurrences(of: ".0k", with: "k") : String(count)
                sample = " (\(volume))"
            } else { sample = "" }
            return name + " " + String(format: "%.1f", value) + " ★" + sample
        }
        ratings = [rating("Audible", book.audibleRating, book.audibleRatingCount),
                   rating("Goodreads", book.goodreadsRating, book.goodreadsRatingCount)].compactMap { $0 }
        if !metadataOnly, let day = ReleaseDay.parse(book.releaseDate), let date = day.date() {
            release = (day > today ? "Releases " : "Released ") + date.formatted(date: .abbreviated, time: .omitted)
        } else { release = nil }
    }
}

struct ExploreDialRecommendation: View {
    let pick: ExploreDialPick
    let detailed: Bool
    let privateMode: Bool
    let catalog: SourceCatalog
    let library: LibraryStore
    let player: PlaybackService
    @Binding var showPlayer: Bool
    let preview: () -> Void
    let add: () -> Void
    let interested: () -> Void
    let read: () -> Void
    let readSeries: () -> Void
    let archive: () -> Void
    let dislike: () -> Void
    private var book: SourceBook { pick.book }

    var body: some View {
        let facts = ExploreRecommendationFacts(book, metadataOnly: catalog.package(book.sourceID)?.metadataOnly ?? true)
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 12) {
                Button(action: preview) {
                    BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID)
                        .frame(width: detailed ? 112 : 80, height: detailed ? 150 : 106)
                        .contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel("Preview " + book.title)
                VStack(alignment: .leading, spacing: 4) {
                    Button(action: preview) {
                        HStack(alignment: .top, spacing: 8) {
                            Text(book.title).font(ListenerTypography.serif(17, weight: .semibold))
                                .fixedSize(horizontal: false, vertical: true)
                                .frame(maxWidth: .infinity, alignment: .leading)
                            Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
                        }.frame(minHeight: 44, alignment: .leading).contentShape(Rectangle())
                    }.buttonStyle(.plain)
                    if privateMode {
                        Text(book.author).font(.subheadline)
                    } else {
                        NavigationLink {
                            CatalogBrowseView(query: book.author, kind: "author", catalog: catalog, store: library,
                                              player: player, showPlayer: $showPlayer)
                        } label: { Text(book.author).font(.subheadline) }
                        if let series = book.series, !SeriesOverviewProjection.name(book).isEmpty {
                            NavigationLink {
                                SeriesOverviewView(seed: book, catalog: catalog, library: library, player: player, showPlayer: $showPlayer)
                            } label: { Text(series).font(.caption) }
                        }
                    }
                    if !facts.narrators.isEmpty {
                        Text("Narrated by").font(.caption).foregroundStyle(.secondary)
                        ForEach(Array(facts.narrators.enumerated()), id: \.offset) { _, name in
                            if privateMode { Text(name).font(.caption) }
                            else {
                                NavigationLink {
                                    CatalogBrowseView(query: name, kind: "narrator", catalog: catalog, store: library,
                                                      player: player, showPlayer: $showPlayer)
                                } label: { Text(name).font(.subheadline) }
                            }
                        }
                        if facts.moreNarrators { Text("…").font(.caption).accessibilityLabel("Additional narrators") }
                    }
                    ForEach(facts.ratings, id: \.self) { Text($0).font(.caption) }
                    if let release = facts.release { Text(release).font(.caption).foregroundStyle(.secondary) }
                }
            }.contentShape(Rectangle()).contextMenu { menuActions }
            if detailed && !facts.tags.isEmpty { Text(facts.tags.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary) }
            Text(pick.reason).font(.subheadline).foregroundStyle(.secondary)
            HStack(spacing: 8) {
                if !privateMode {
                    Button("Mark as read", action: read).frame(minHeight: 44)
                    Button(action: interested) { Image(systemName: "bookmark").frame(width: 44, height: 44) }
                        .accessibilityLabel("Mark interested in " + book.title)
                }
                Spacer(minLength: 0)
                Button(action: add) {
                    Label("Add to library", systemImage: "plus").frame(minHeight: 44)
                }.labelStyle(.iconOnly).frame(width: 44).accessibilityLabel("Add " + book.title + " to library")
                Menu { menuActions } label: {
                    Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel("Options for " + book.title)
            }.buttonStyle(.borderless)
            Divider()
        }
    }

    private var menuActions: some View {
        DiscoveryRecommendationActions(book: book, markRead: privateMode ? nil : read,
                                       markSeries: privateMode ? nil : readSeries,
                                       archive: archive, dislike: dislike)
    }
}
