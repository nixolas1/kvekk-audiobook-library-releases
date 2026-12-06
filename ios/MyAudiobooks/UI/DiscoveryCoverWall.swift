import SwiftUI

struct DiscoveryCoverWall: View {
    let books: [ExploreRatingBook]
    let verdict: (String) -> String?
    let rate: (SourceBook, String) -> Void
    let preview: (SourceBook) -> Void
    var viewed: (String) -> Void = { _ in }
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 140), spacing: 16)], alignment: .leading, spacing: 24) {
            ForEach(books) { entry in
                VStack(alignment: .leading, spacing: 6) {
                    Button { rate(entry.book, "liked") } label: {
                        BookArtwork(title: entry.book.title, coverURL: entry.book.coverURL).frame(height: 184).frame(maxWidth: .infinity).contentShape(Rectangle())
                            .overlay(alignment: .topTrailing) {
                                if let value = verdict(entry.id) { Image(systemName: value == "liked" ? "hand.thumbsup.fill" : "hand.thumbsdown.fill").padding(8).background(.regularMaterial, in: Circle()).padding(4).accessibilityHidden(true).transition(reduceMotion ? .identity : .opacity) }
                            }
                    }.buttonStyle(.plain)
                        .highPriorityGesture(LongPressGesture(minimumDuration: 0.6).onEnded { _ in rate(entry.book, "disliked") })
                        .accessibilityValue(verdict(entry.id) == "liked" ? "Liked" : verdict(entry.id) == "disliked" ? "Not for Me" : "Not Rated")
                        .accessibilityLabel("Like " + entry.book.title).accessibilityHint("Rates this finished book. Not for Me is also available below.")
                    Button { preview(entry.book) } label: { HStack(alignment: .top) { Text(entry.book.title).font(.headline).foregroundStyle(.primary).fixedSize(horizontal: false, vertical: true); Image(systemName: "chevron.right") }.frame(minHeight: 44, alignment: .leading).contentShape(Rectangle()) }.buttonStyle(.plain)
                    Text(entry.book.author).font(.caption).foregroundStyle(.secondary)
                    HStack {
                        Button { rate(entry.book, "liked") } label: { Image(systemName: "hand.thumbsup").frame(width: 44, height: 44).contentShape(Rectangle()) }.accessibilityLabel("Like " + entry.book.title)
                        Button { rate(entry.book, "disliked") } label: { Image(systemName: "hand.thumbsdown").frame(width: 44, height: 44).contentShape(Rectangle()) }.accessibilityLabel("Not for Me, " + entry.book.title)
                    }.buttonStyle(.borderless)
                }.onAppear { viewed(entry.id) }
            }
        }
    }
}
struct DiscoveryBookPreview: View {
    let book: SourceBook
    let catalog: SourceCatalog
    @Bindable var library: LibraryStore
    @State private var added = false
    @State private var interested = false
    @State private var findSources = false
    @State private var error: String?
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                BookArtwork(title: book.title, coverURL: book.coverURL).frame(height: 220).frame(maxWidth: .infinity)
                Text(book.title).font(.title2.weight(.semibold))
                Text(book.author).foregroundStyle(.secondary)
                if !book.summary.isEmpty { Text(book.summary) }
                Text("Book information · listening sources not checked.").font(.caption).foregroundStyle(.secondary)
                Button("Find Listening Sources", systemImage: "headphones") { findSources = true }
            }.padding(20)
        }.navigationTitle("Book Preview").navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .bottom) {
            HStack {
                Button(added ? "Added" : "Add to Library", systemImage: added ? "checkmark" : "plus") { do { _ = try library.acquisitionTarget(for: book); added = true } catch { self.error = error.localizedDescription } }.buttonStyle(.bordered).disabled(added)
                Button(interested ? "Interested" : "Mark Interested", systemImage: interested ? "bookmark.fill" : "bookmark") { do { try library.toggleInterested(book); interested.toggle() } catch { self.error = error.localizedDescription } }.buttonStyle(.bordered)
            }.padding(.horizontal).padding(.vertical, 8).background(.bar)
        }
        .task(id: library.stateRevision) {
            interested = library.isInterested(book)
            let key = book.workKey
            added = library.books.contains { $0.sourceSeed.workKey == key && book.matchesDetailOffer($0.sourceSeed) }
        }
        .navigationDestination(isPresented: $findSources) { SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: library) }
        .alert("Book Couldn’t Be Saved", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) { Button("OK") { error = nil } } message: { Text(error ?? "") }
    }
}
