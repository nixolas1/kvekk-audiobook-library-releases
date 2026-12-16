import SwiftUI

struct LibbyLoanFilter: Identifiable, Equatable {
    let id: String
    let label: String
    var count: Int

    static func key(library: String?, name: String?) -> String? {
        if let library { return "key:" + library.lowercased() }
        if let name { return "name:" + name.lowercased() }
        return nil
    }
    static func key(for loan: LibbyLoan) -> String? { key(library: loan.libraryKey, name: loan.libraryName) }

    static func filters(loans: [LibbyLoan], cards: [LibbyCard]) -> [Self] {
        guard !loans.isEmpty else { return [] }
        var groups: [Self] = []
        func add(_ library: String?, _ name: String?, loan: Bool) {
            guard let id = key(library: library, name: name), let label = name ?? library else { return }
            if let index = groups.firstIndex(where: { $0.id == id }) {
                if loan { groups[index].count += 1 }
            } else { groups.append(Self(id: id, label: label, count: loan ? 1 : 0)) }
        }
        for card in cards { add(card.libraryKey, card.libraryName, loan: false) }
        for loan in loans { add(loan.libraryKey, loan.libraryName, loan: true) }
        return groups.count > 1 ? groups : []
    }
}

struct LibbyLoanSection: View {
    @Environment(\.listenerPalette) private var palette
    @Environment(LibbyAccountService.self) private var account
    @State private var selection: String?
    private var filters: [LibbyLoanFilter] { LibbyLoanFilter.filters(loans: account.loans, cards: account.cards) }

    var body: some View {
        let options = filters
        let selected = options.first { $0.id == selection }
        let loans = account.loans.filter { selected == nil || LibbyLoanFilter.key(for: $0) == selected?.id }
        Section("Audiobook loans") {
            if !options.isEmpty {
                ScrollView(.horizontal) {
                    HStack(spacing: 8) {
                        chip("All (\(account.loans.count))", id: nil, selected: selected == nil)
                        ForEach(options) { option in
                            chip("\(option.label) (\(option.count))", id: option.id, selected: option.id == selected?.id)
                        }
                    }
                }.scrollIndicators(.hidden)
            }
            if loans.isEmpty && !account.isBusy && account.failedAccountIDs.isEmpty {
                Text(selected.map { "No audiobook loans at \($0.label)." } ?? "No audiobook loans. Choose a title in Explore to borrow it.")
                    .foregroundStyle(palette.onSurfaceVariant)
            }
            ForEach(loans) { loan in
                VStack(alignment: .leading, spacing: 8) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(loan.title).font(.headline)
                        Text(loan.author).foregroundStyle(palette.onSurfaceVariant)
                        Text(attribution(loan)).font(.subheadline)
                    }
                    LibbyLoanActions(loan: loan)
                    if let url = loan.titleURL {
                        Link("Open title in Libby", destination: url).buttonStyle(.borderless)
                    }
                }.padding(.vertical, 4)
            }
        }.onChange(of: options.map(\.id)) { _, ids in
            if let selection, !ids.contains(selection) { self.selection = nil }
        }
    }

    private func chip(_ text: String, id: String?, selected: Bool) -> some View {
        Button { selection = id } label: {
            HStack(spacing: 4) {
                if selected { Image(systemName: "checkmark") }
                Text(text)
            }.font(.subheadline).padding(.horizontal, 8).frame(minHeight: 44)
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func attribution(_ loan: LibbyLoan) -> String {
        let peers = account.cards.filter {
            LibbyLoanFilter.key(library: $0.libraryKey, name: $0.libraryName) == LibbyLoanFilter.key(for: loan)
        }
        let libraryName = loan.libraryName ?? account.activeLibraries.first { $0.key == loan.libraryKey }?.name ?? loan.libraryKey
        var parts = [libraryName].compactMap { $0 }
        if let card = peers.first(where: { $0.id == loan.cardID }), peers.count > 1 || libraryName == nil {
            parts.append(account.cardLabel(card, among: peers))
        }
        if let due = loan.dueAt {
            parts.append("Due \(due.formatted(date: .abbreviated, time: .omitted))")
        }
        return parts.joined(separator: " · ")
    }
}

struct LibbyLoanActions: View {
    @Environment(\.listenerPalette) private var palette
    let loan: LibbyLoan
    var targetBookID: String? = nil
    @Environment(LibbyAccountService.self) private var account
    @Environment(LibraryStore.self) private var store
    @Environment(PlaybackService.self) private var player
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(\.libbyDownloads) private var downloads
    @State private var error: String?

    var body: some View {
        let _ = store.stateRevision
        if let book = LibbyLoanAcquisition.offlineBook(for: loan, in: store) {
            Button { play(book) } label: { Label("Play offline", systemImage: "play.fill") }
                .buttonStyle(.bordered)
        } else if let downloads, downloads.jobs.contains(where: {
            $0.state != .cancelled && $0.state != .ready && $0.loanID == loan.id && downloads.matchingLoan(for: $0) == loan
        }) {
            NavigationLink { DownloadsView(store: store, player: player).navigationTitle("Downloads") } label: {
                Label("View in Downloads", systemImage: "arrow.down.circle")
            }.buttonStyle(.borderless)
        } else if let due = loan.dueAt, due <= Date() {
            Text("Loan expired. Renew in Libby.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
        } else if downloads == nil {
            Text("Downloads are unavailable.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
        } else {
            Button {
                do {
                    error = nil
                    let reference = loan.libraryKey.flatMap { LibbyTitleReference(libraryKey: $0, titleID: loan.titleID) }
                    let destination = LibbyLoanDestination(store: store, targetBookID: targetBookID,
                                                           reference: reference, loan: loan)
                    try destination.enqueue(loan: loan, store: store, account: account, downloads: downloads)
                } catch { self.error = error.localizedDescription }
            } label: { Label("Download", systemImage: "arrow.down.circle") }
            .buttonStyle(.bordered)
            .disabled(account.isBusy)
        }
        if let error { Text(error).font(.subheadline).foregroundStyle(.red) }
    }

    private func play(_ book: LibraryBook) {
        do {
            guard LibbyLoanAcquisition.offlineBook(for: loan, in: store)?.id == book.id else { throw LibraryError.missingBook }
            try player.load(bookID: book.id, title: book.title, urls: store.urls(for: book),
                            trackIndex: book.trackIndex, positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title))
            player.play()
            openPlayer()
        } catch { self.error = "Couldn’t open this audio. Check the files in your library." }
    }
}
