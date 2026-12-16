import SwiftUI

struct SeriesOverviewView: View {
    let seed: SourceBook
    let catalog: SourceCatalog
    @Bindable var library: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @State private var projection = SeriesOverviewProjection(works: [], nextID: nil)
    @State private var incoming: [SourceBook] = []
    @State private var loading = false
    @State private var failures: [String] = []
    @State private var retry = 0
    @State private var reviewing = false
    @State private var readNotice: DiscoveryReadNotice?
    @State private var selected: SourceBook?
    @State private var expanded = Set<String>()
    @State private var reveal = false
    @State private var fan = SeriesCoverFan()
    @State private var playback = BookPlaybackCommand()
    @Environment(\.audiobookshelf) private var audiobookshelf
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.listenerOpenBook) private var openBook
    @Environment(AudibleAccountService.self) private var audible
    @Environment(LanguagePreferences.self) private var languages

    private var name: String { SeriesOverviewProjection.name(seed) }
    private var context: String {
        DiscoveryRules.catalogScope(catalog, market: audible.market.id) + seed.id
    }
    private var projectionKey: Int {
        var hash = Hasher()
        hash.combine(incoming)
        hash.combine(languages.filter.allowed)
        hash.combine(languages.filter.includeUnknown)
        hash.combine(reveal)
        hash.combine(library.stateRevision)
        hash.combine(audiobookshelf?.streamableBookIDs)
        for book in library.books {
            hash.combine(book.id)
            hash.combine(book.finished)
            hash.combine(book.series)
            hash.combine(book.audioDirectory)
            hash.combine(book.tracksData)
        }
        return hash.finalize()
    }
    private var follows: [LibraryFollow] {
        library.follows.filter { SeriesOverviewProjection.matchesFollow($0, name: name) }
    }
    private var reviewSeed: SourceBook? {
        if seed.sourceID != "discovery.series" { return seed }
        let members = projection.works.map(\.preferred)
        return Set(members.map { LibraryPresentation.seriesKey($0) }).count == 1 ? members.first : nil
    }
    private var resume: LibraryBook? {
        let playable = Set(projection.works.compactMap(\.localID))
        return library.books.filter { playable.contains($0.id) && !library.libraryFinished($0) && ($0.trackIndex > 0 || $0.positionSeconds > 0) }
            .max { ($0.lastPlayedAt ?? .distantPast) < ($1.lastPlayedAt ?? .distantPast) }
    }

    var body: some View {
        let covers = projection.covers
        List {
            Section { summary(covers) }.listRowSeparator(.hidden)
            let main = projection.works.filter { !$0.extra }
            if !main.isEmpty { Section("Main sequence") { ForEach(main) { workRow($0) } } }
            let extras = projection.works.filter(\.extra)
            if !extras.isEmpty { Section("Extras and other positions") { ForEach(extras) { workRow($0) } } }
            if !loading && projection.works.isEmpty {
                ContentUnavailableView("No series books found", systemImage: "books.vertical",
                                       description: Text("Try another catalog or return to your saved books."))
            }
            if !failures.isEmpty {
                Section {
                    Text("Couldn’t check " + failures.joined(separator: ", ") + ". Saved books remain available.")
                        .font(.footnote).foregroundStyle(.secondary)
                    Button("Try again") { retry += 1 }
                }
            }
            if !projection.works.isEmpty {
                DisclosureGroup("About known books") {
                    Text("Gaps, conflicting titles and extra stories can leave the next unread book uncertain.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
        }.listStyle(.plain)
        .navigationTitle("Series").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                let followed = !follows.isEmpty
                Button(action: toggleFollow) {
                    Image(systemName: followed ? "bookmark.fill" : "bookmark").frame(width: 44, height: 44)
                }.disabled(name.isEmpty)
                    .accessibilityLabel(followed ? "Unfollow series" : "Follow series")
                    .accessibilityValue(followed ? "Following" : "Not following")
                    .accessibilityIdentifier("series-follow")
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button("Mark books read…", systemImage: "checkmark.circle") { reviewing = true }
                        .disabled(reviewSeed == nil || projection.works.isEmpty)
                    Button("Refresh catalogs", systemImage: "arrow.clockwise") { retry += 1 }
                } label: { Image(systemName: "ellipsis").frame(width: 44, height: 44) }
                    .accessibilityLabel("Series options")
            }
        }
        .onChange(of: languages.filter) { _, _ in reveal = false }
        .task(id: context + String(retry)) { await load() }
        .task(id: projectionKey) { await prepare() }
        .onDisappear { playback.cancel() }
        .task(id: covers.count > 1) {
            guard covers.count > 1, !fan.opened else { return }
            if reduceMotion { fan.open(count: covers.count); return }
            // Commit the initial centered stack before animating, including when covers arrive late.
            do { try await Task.sleep(for: .milliseconds(32)) } catch { return }
            withAnimation(.timingCurve(0.4, 0, 0.2, 1, duration: 0.56)) { fan.open(count: covers.count) }
        }
        .sheet(isPresented: $reviewing) {
            if let reviewSeed {
                SeriesReadSelectionSheet(seed: reviewSeed, known: projection.works.flatMap(\.editions), store: library,
                                         catalog: catalog, onUndoAvailable: { readNotice = DiscoveryReadNotice($0, message: "Books marked read") })
            }
        }
        .discoveryReadNotice($readNotice, store: library)
        .navigationDestination(item: $selected) { book in
            SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: library)
        }
    }

    private func summary(_ covers: [SourceBook]) -> some View {
        let total = projection.works.count
        let finished = projection.works.filter(\.finished).count
        return VStack(spacing: 8) {
            if !covers.isEmpty {
                ZStack {
                    ForEach(Array(covers.enumerated()), id: \.element.id) { index, book in
                        let point = SeriesCoverFan.placement(index: index, count: covers.count,
                                                           spread: fan.spread(count: covers.count, reduceMotion: reduceMotion))
                        BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID)
                            .frame(width: 113, height: 113)
                            .shadow(color: .black.opacity(0.2), radius: 6, y: 4)
                            .scaleEffect(point.scale)
                            .rotationEffect(.degrees(point.angle), anchor: UnitPoint(x: 0.5, y: 0.9))
                            .offset(x: point.x, y: point.y)
                            .zIndex(point.depth)
                    }
                }.frame(maxWidth: .infinity).frame(height: 147).accessibilityHidden(true)
            }
            Text(name.isEmpty ? "Series" : name).font(ListenerTypography.serif(28, weight: .semibold))
            if !seed.author.isEmpty { Text(seed.author).foregroundStyle(.secondary) }
            if total > 0 {
                Text("\(finished) of \(total) known books finished").font(.subheadline)
                ProgressView(value: Double(finished), total: Double(total)).accessibilityHidden(true)
            }
            if let resume {
                Button { play(resume) } label: {
                    Label(playback.openingID == resume.id ? "Opening…" : "Resume " + resume.title, systemImage: "play.fill")
                        .lineLimit(2).frame(minHeight: 44)
                }.buttonStyle(.borderless).disabled(playback.openingID == resume.id)
            }
            DiscoveryLanguageReveal(count: projection.hiddenByLanguage, reveal: $reveal)
            if loading { ProgressView().accessibilityLabel("Checking series catalogs") }
        }.frame(maxWidth: .infinity).multilineTextAlignment(.center).padding(.vertical, 8)
    }

    private func workRow(_ work: SeriesOverviewWork) -> some View {
        let book = work.preferred
        let isExpanded = expanded.contains(work.id)
        let local = work.localID.flatMap { id in library.books.first { $0.id == id } }
        return VStack(alignment: .leading, spacing: 4) {
            Button {
                if let local { openBook(local) } else { selected = book }
            } label: {
                HStack(spacing: 12) {
                    BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID, bookID: local?.id)
                        .frame(width: 60, height: 72)
                    VStack(alignment: .leading, spacing: 4) {
                        if let position = work.position {
                            Text("Book " + String(format: "%g", position) + (work.id == projection.nextID ? " · Next unread" : ""))
                                .foregroundStyle(.secondary).font(.caption)
                        }
                        Text(work.title).font(.headline)
                        if work.ambiguous { Text("Another title has this position").foregroundStyle(.secondary).font(.caption) }
                        recordingFacts(book)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    Image(systemName: "chevron.right").foregroundStyle(.secondary)
                }.contentShape(Rectangle())
            }.buttonStyle(.plain)
            HStack(spacing: 8) {
                Label(work.finished ? "Read" : "Unread", systemImage: work.finished ? "checkmark.circle.fill" : "circle")
                if let language = book.language, !language.isEmpty { Text(language).lineLimit(1) }
                Spacer(minLength: 0)
                if work.editions.count > 1 {
                    Button {
                        if !expanded.insert(work.id).inserted { expanded.remove(work.id) }
                    } label: {
                        HStack(spacing: 4) {
                            Text("\(work.editions.count) editions")
                            Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                        }.frame(minHeight: 44).contentShape(Rectangle())
                    }.buttonStyle(.borderless)
                        .accessibilityValue(isExpanded ? "Expanded" : "Collapsed")
                }
            }.font(.subheadline).foregroundStyle(.secondary)
            if isExpanded {
                ForEach(work.editions.dropFirst()) { edition in
                    Button { selected = edition } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(edition.title)
                            if let language = edition.language, !language.isEmpty { Text(language).font(.caption) }
                            recordingFacts(edition)
                        }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
                    }.buttonStyle(.plain).padding(.leading, 16)
                }
            }
            if work.id == projection.nextID {
                if let local {
                    Button(playback.openingID == local.id ? "Opening…" : "Play", systemImage: "play.fill") { play(local) }
                        .listenerProminent().disabled(playback.openingID == local.id)
                } else {
                    Button("Find audio", systemImage: "headphones") { selected = book }.buttonStyle(.bordered)
                }
            }
        }.padding(.vertical, 4)
    }

    @ViewBuilder private func recordingFacts(_ book: SourceBook) -> some View {
        let facts = [book.narrator, book.releaseDate].compactMap { $0 }.filter { !$0.isEmpty }
        if !facts.isEmpty { Text(facts.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary) }
    }

    private func toggleFollow() {
        do {
            if follows.isEmpty { try library.follow(kind: "series", name: name) }
            else { for follow in follows { try library.unfollow(kind: "series", name: follow.name) } }
        } catch { library.errorMessage = error.localizedDescription }
    }

    private func play(_ book: LibraryBook) {
        playback.start(book, library: library, player: player, server: audiobookshelf) { showPlayer = true }
    }

    private func prepare() async {
        let streaming = audiobookshelf?.streamableBookIDs ?? []
        let saved = library.presentedLibraryBooks.map {
            (book: $0.sourceSeed, id: $0.id, finished: library.libraryFinished($0),
             audio: streaming.contains($0.id) || library.hasAudio($0))
        }
        let seed = self.seed, filter = languages.filter, reveal = self.reveal
        let candidates = (seed.sourceID == "discovery.series" ? [] : [seed]) + incoming
        let worker = Task.detached(priority: .userInitiated) {
            SeriesOverviewProjection.make(seed: seed, candidates: candidates, saved: saved, language: filter, reveal: reveal)
        }
        let result = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
        guard !Task.isCancelled else { return }
        projection = result
    }

    private func load() async {
        loading = true
        failures = []
        var books: [SourceBook] = []
        for package in catalog.enabledPackages {
            do { books += try await catalog.searchBooks(name.isEmpty ? seed.title : name, sourceID: package.id) }
            catch is CancellationError { return }
            catch { failures.append(package.name) }
            guard !Task.isCancelled else { return }
        }
        incoming = books
        loading = false
    }
}
