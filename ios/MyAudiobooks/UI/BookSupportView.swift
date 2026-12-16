import SwiftUI

struct SavedBookPlayback: View {
    let book: LibraryBook
    let store: LibraryStore
    let player: PlaybackService
    @Binding var showPlayer: Bool
    let catalog: SourceCatalog?
    let offers: [SourceBook]
    @Environment(\.audiobookshelf) private var audiobookshelf
    @State private var playback = BookPlaybackCommand()

    private var finished: Bool { store.libraryFinished(book) }
    private var label: String {
        if finished { return "Listen again" }
        return book.positionSeconds > 0 || book.trackIndex > 0 ? "Continue listening" : "Play"
    }
    private var showSupport: Bool {
        guard finished, let origin = store.acquisitionSourceID(for: book.id), origin == "audiobookbay" else { return false }
        _ = store.stateRevision
        let feedback = store.feedback(for: book.sourceSeed) ?? store.libraryCompanions[book.id].flatMap { store.feedback(for: $0.sourceSeed) }
        return BookSupport.eligible(finished: finished, feedback: feedback, acquisitionSourceID: origin)
    }
    var body: some View {
        VStack(spacing: 0) {
            Button {
                playback.start(book, library: store, player: player, server: audiobookshelf) { showPlayer = true }
            } label: {
                Label(playback.openingID == book.id ? "Opening…" : label, systemImage: "play.fill")
                    .frame(maxWidth: .infinity, minHeight: 48)
            }.listenerProminent()
                .disabled(playback.openingID == book.id)
            if let catalog, showSupport {
                BookSupportInsight(book: book, catalog: catalog, store: store, offers: offers)
                    .padding(.top, 24)
            }
        }.onDisappear { playback.cancel() }
    }
}

struct WorldCatLink: View {
    let book: SourceBook
    var body: some View {
        if let url = BookSupport.worldCat(book) {
            Link(destination: url) {
                Label("Find in a library on WorldCat", systemImage: "building.columns")
                    .font(.subheadline).frame(minHeight: 44)
            }
        }
    }
}

private struct BookSupportInsight: View {
    let book: LibraryBook
    let catalog: SourceCatalog
    let store: LibraryStore
    let offers: [SourceBook]
    @Environment(\.listenerPalette) private var palette
    @State private var merchants: [BookMerchant] = []
    @State private var loadedID: String?
    @State private var retry = 0
    @State private var loading = false
    @State private var stale = false
    @State private var expanded = false
    @State private var edition: SourceBook?

    private var native: [SourceBook] {
        BookSupport.nativeOffers(seed: book.sourceSeed, offers: offers, enabled: catalog.enabledIDs)
    }
    private var goodreadsID: String? {
        guard catalog.enabledIDs.contains("goodreads"), catalog.package("goodreads") != nil else { return nil }
        return BookSupport.goodreadsID(seed: book.sourceSeed, offers: offers)
    }
    private var visibleLinks: [BookMerchant] {
        guard let id = goodreadsID, id == loadedID else { return [] }
        return merchants
    }
    var body: some View {
        let matches = native
        let links = visibleLinks
        let id = goodreadsID
        VStack(alignment: .leading, spacing: 4) {
            Text("Enjoyed this book?").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
            Text("Buy a copy to support the author").font(ListenerTypography.serif(20))
            ForEach(matches.prefix(expanded ? matches.count : 4), id: \.recordingID) { offer in
                Button { edition = offer } label: {
                    shop(catalog.package(offer.sourceID)?.name ?? offer.sourceID,
                         detail: [offer.narrator, offer.price].compactMap { $0 }.joined(separator: " · "), audio: true, native: true)
                }.buttonStyle(.plain)
            }
            ForEach(links.prefix(expanded ? links.count : max(0, 4 - matches.count))) { merchant in
                Link(destination: merchant.destination) {
                    shop(merchant.name, detail: merchant.audiobook ? "Audiobook" : "Check format in store", audio: merchant.audiobook, native: false)
                }
            }
            if matches.count + links.count > 4 {
                Button(expanded ? "Fewer stores" : "More stores") { expanded.toggle() }.frame(minHeight: 44)
            }
            if loading { ProgressView("Checking stores…").font(.footnote) }
            else if stale && id != nil {
                Text(links.isEmpty ? "Couldn’t load retailer links." : "Showing previously checked links.")
                    .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                Button("Retry") { retry += 1 }.frame(minHeight: 44)
            } else if matches.isEmpty && links.isEmpty {
                Text("No matching stores found in your enabled sources.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
        }
        .padding(16).frame(maxWidth: .infinity, alignment: .leading)
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(palette.outlineVariant))
        .padding(.top, 13)
        .overlay(alignment: .topLeading) {
            Image(systemName: "heart.fill").font(.system(size: 18)).foregroundStyle(palette.primary)
                .frame(width: 26, height: 26).background(palette.background, in: Circle())
                .padding(.leading, 16).accessibilityHidden(true)
        }
        .task(id: (id ?? "") + "-" + String(retry)) {
            if loadedID != id { merchants = []; stale = false; loadedID = id }
            guard let id else { loading = false; return }
            loading = true
            defer { if !Task.isCancelled { loading = false } }
            do {
                let result = try await BookMerchantCache.shared.links(seed: book.sourceSeed, id: id, refresh: retry > 0)
                guard !Task.isCancelled, goodreadsID == id else { return }
                merchants = result.links
                stale = result.stale
            } catch { if !Task.isCancelled { stale = true } }
        }
        .onChange(of: catalog.enabledIDs) { _, enabled in
            if let edition, !enabled.contains(edition.sourceID) { self.edition = nil }
        }
        .sheet(item: $edition) { selected in
            if catalog.enabledIDs.contains(selected.sourceID), let provider = catalog.provider(selected.sourceID) {
                NavigationStack {
                    VStack(alignment: .leading, spacing: 12) {
                        Text(selected.title).font(.headline)
                        if let narrator = selected.narrator { Text(narrator).font(.subheadline) }
                        provider.offerView(book: selected, targetBookID: book.id, catalog: catalog, store: store)
                    }.padding(24).navigationTitle(provider.name).navigationBarTitleDisplayMode(.inline)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { edition = nil } } }
                }.presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
            }
        }
    }

    private func shop(_ name: String, detail: String, audio: Bool, native: Bool) -> some View {
        HStack(spacing: 12) {
            Image(systemName: audio ? "headphones" : "bag").foregroundStyle(palette.onSurfaceVariant)
            VStack(alignment: .leading, spacing: 2) {
                Text(name).font(.subheadline.weight(.medium)).foregroundStyle(palette.onSurface)
                Text(detail.isEmpty ? "Audiobook" : detail).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
            Spacer(minLength: 0)
            Image(systemName: native ? "chevron.right" : "arrow.up.right.square").foregroundStyle(palette.onSurfaceVariant)
        }.frame(minHeight: 48).contentShape(Rectangle())
    }
}
