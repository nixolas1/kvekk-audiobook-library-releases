import SwiftUI

struct DiscoveryCoverWall: View {
    let books: [ExploreRatingBook]
    let verdict: (String) -> String?
    let rate: (SourceBook, String) -> Void
    let preview: (SourceBook) -> Void
    var viewed: (String) -> Void = { _ in }
    var privateMode = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 132), spacing: 16)], alignment: .leading, spacing: 20) {
            ForEach(books) { entry in
                VStack(alignment: .leading, spacing: 4) {
                    cover(entry)
                    Button { preview(entry.book) } label: {
                        HStack(alignment: .top, spacing: 4) {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(entry.book.title).font(.headline).foregroundStyle(.primary)
                                    .fixedSize(horizontal: false, vertical: true)
                                Text(entry.book.author).font(.caption).foregroundStyle(.secondary)
                            }.frame(maxWidth: .infinity, alignment: .leading)
                            Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
                        }.frame(minHeight: 44, alignment: .leading).contentShape(Rectangle())
                    }.buttonStyle(.plain)
                    HStack(spacing: 8) {
                        Button { rate(entry.book, "liked") } label: {
                            Image(systemName: "hand.thumbsup").frame(width: 44, height: 44).contentShape(Rectangle())
                        }.accessibilityLabel("Like " + entry.book.title)
                        Button { rate(entry.book, "disliked") } label: {
                            Image(systemName: "hand.thumbsdown").frame(width: 44, height: 44).contentShape(Rectangle())
                        }.accessibilityLabel("Dislike " + entry.book.title)
                    }.buttonStyle(.borderless)
                }.onAppear { viewed(entry.id) }
            }
        }
    }

    private func cover(_ entry: ExploreRatingBook) -> some View {
        let value = verdict(entry.id)
        let state = value == "liked" ? "Liked" : value == "disliked" ? "Disliked" : "Not rated"
        let shape = RoundedRectangle(cornerRadius: 10)
        return BookArtwork(title: entry.book.title, coverURL: entry.book.coverURL, sourceID: entry.book.sourceID)
            .frame(height: 176).frame(maxWidth: .infinity)
            .overlay(alignment: .topLeading) {
                if entry.inLibrary { badge("bookmark.fill") }
            }
            .overlay(alignment: .topTrailing) {
                if value == "liked" || value == "disliked" {
                    badge(value == "liked" ? "hand.thumbsup.fill" : "hand.thumbsdown.fill")
                        .transition(reduceMotion ? .identity : .opacity)
                }
            }
            .clipShape(shape).contentShape(shape)
            .gesture(LongPressGesture(minimumDuration: 0.6).exclusively(before: TapGesture()).onEnded { action in
                switch action {
                case .first: rate(entry.book, "disliked")
                case .second: rate(entry.book, "liked")
                }
            })
            .accessibilityElement(children: .ignore)
            .accessibilityAddTraits(.isButton)
            .accessibilityLabel(entry.book.title)
            .accessibilityValue(state + (entry.inLibrary ? ", In your library" : ""))
            .accessibilityHint(privateMode ? "Rates this book for this session only." : "Rates this finished book.")
            .accessibilityAction { rate(entry.book, "liked") }
            .accessibilityAction(named: "Like") { rate(entry.book, "liked") }
            .accessibilityAction(named: "Dislike") { rate(entry.book, "disliked") }
            .accessibilityAction(named: "Preview") { preview(entry.book) }
    }

    private func badge(_ icon: String) -> some View {
        Image(systemName: icon).font(.subheadline).padding(8).background(.regularMaterial, in: Circle())
            .padding(4).allowsHitTesting(false).accessibilityHidden(true)
    }
}

struct DiscoveryBookPreview: View {
    let book: SourceBook
    let catalog: SourceCatalog
    @Bindable var library: LibraryStore
    var privateMode = false
    @State private var added = false
    @State private var interested = false
    @State private var findSources = false
    @State private var error: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID)
                    .frame(height: 220).frame(maxWidth: .infinity)
                Text(book.title).font(.title2.weight(.semibold))
                Text(book.author).foregroundStyle(.secondary)
                if let series = book.series { Text(series).font(.subheadline) }
                if let narrator = book.narrator, !narrator.isEmpty { Text("Narrated by " + narrator).font(.subheadline) }
                if !book.summary.isEmpty { Text(book.summary) }
                if privateMode {
                    Text("Only Add to library saves this book. Your ratings stay in Fresh start.")
                        .font(.footnote).foregroundStyle(.secondary)
                } else {
                    Text("Listening sources haven’t been checked yet.").font(.caption).foregroundStyle(.secondary)
                    Button("Find listening sources", systemImage: "headphones") { findSources = true }
                }
            }.padding(20)
        }.navigationTitle("Book preview").navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .bottom) {
            HStack(spacing: 8) {
                Button(added ? "Added" : "Add to library", systemImage: added ? "checkmark" : "plus") {
                    do { _ = try library.acquisitionTarget(for: book); added = true }
                    catch { self.error = error.localizedDescription }
                }.listenerProminent().disabled(added)
                if !privateMode {
                    Button("Interested", systemImage: interested ? "bookmark.fill" : "bookmark") {
                        do { try library.toggleInterested(book); interested.toggle() }
                        catch { self.error = error.localizedDescription }
                    }.buttonStyle(.bordered).accessibilityValue(interested ? "Selected" : "Not selected")
                }
            }.frame(maxWidth: .infinity, minHeight: 48).padding(.horizontal).padding(.vertical, 8).background(.bar)
        }
        .task(id: library.stateRevision) {
            interested = !privateMode && library.isInterested(book)
            let saved = library.books.map(\.sourceSeed), target = book
            let member = await Task.detached { DiscoveryOwnership(saved).contains(target) }.value
            if !Task.isCancelled { added = member }
        }
        .navigationDestination(isPresented: $findSources) {
            SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: library)
        }
        .alert("Book couldn’t be saved", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("OK") { error = nil }
        } message: { Text(error ?? "") }
    }
}
