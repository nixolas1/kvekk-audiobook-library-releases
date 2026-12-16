import SwiftUI

/// Lives under the recording facts in each library's comparison row.
struct LibbyOfferView: View {
    @Environment(\.listenerPalette) private var palette
    let book: SourceBook
    var targetBookID: String? = nil
    @Environment(LibbyAccountService.self) private var account
    @Environment(LibraryStore.self) private var store
    @Environment(\.libbyDownloads) private var downloads
    @Environment(\.scenePhase) private var scenePhase
    @State private var requests = SourceRequestLifecycle()
    @State private var options: [LibbyLendingOption] = []
    @State private var selection: LibbyLendingOption?
    @State private var destination: LibbyLoanDestination?
    @State private var submitting: LibbyLendingAction?
    @State private var error: String?
    @State private var refresh: Task<Void, Never>?

    var body: some View {
        Group {
            if let reference = LibbyTitleReference(book) {
                offer(reference)
            } else if let legacy = LibbyTitleReference(book, allowLegacy: true) {
                Link("Open title in Libby", destination: legacy.url)
            } else {
                Text("Refresh search to check this Libby title.").foregroundStyle(palette.onSurfaceVariant)
            }
        }
        .task(id: book.id) { await account.refreshIfNeeded() }
        .onChange(of: scenePhase) { _, phase in
            guard phase == .active, account.isConnected, !account.isBusy, submitting == nil else { return }
            clearOptions()
            refresh = Task { await account.refresh() }
        }
        .onChange(of: account.accountGeneration) { _, _ in if submitting == nil { clearOptions() } }
        .onDisappear {
            requests.cancel()
            refresh?.cancel()
            clearOptions()
        }
        .confirmationDialog("Confirm with Libby",
            isPresented: Binding(get: { selection != nil }, set: { if !$0 { selection = nil } }),
            titleVisibility: .visible, presenting: selection) { selected in
                Button(selected.action.label) { confirm(selected) }
                Button("Cancel", role: .cancel) {}
            } message: { selected in
                Text(confirmation(selected))
            }
    }

    @ViewBuilder private func offer(_ reference: LibbyTitleReference) -> some View {
        let matching = account.loans.filter { $0.matches(reference) }
        let holds = account.holds.filter { $0.titleID == reference.titleID && $0.card.libraryKeys.contains(reference.libraryKey) }
        let cards = account.cards.filter { $0.libraryKeys.contains(reference.libraryKey) }
        if let submitting {
            ProgressView(submitting.isBorrow ? "Confirming your loan…" : "Confirming your hold…")
        } else if requests.busy {
            ProgressView("Checking cards and availability…")
        } else if !account.isConnected {
            NavigationLink("Connect Libby") { LibbyAccountView() }
        } else if account.activity == .refreshing {
            ProgressView("Refreshing loans…")
        } else {
            ForEach(matching) { loan in
                let card = cards.first { $0.id == loan.cardID }
                let name = cards.count > 1 ? card.map { account.cardLabel($0, among: cards) } : nil
                let due = loan.dueAt.map { "Due " + $0.formatted(date: .abbreviated, time: .omitted) }
                Text(["In your loans", name, due].compactMap { $0 }.joined(separator: " · ")).font(.subheadline)
                LibbyLoanActions(loan: loan, targetBookID: targetBookID)
            }
            ForEach(holds) { hold in
                let position = hold.position.map { "#\($0) in line" }
                let name = cards.count > 1 ? account.cardLabel(hold.card, among: cards) : nil
                Text(["On hold", name, position].compactMap { $0 }.joined(separator: " · ")).font(.subheadline)
            }
            if matching.isEmpty && (holds.isEmpty || holds.count < cards.count) {
                if options.isEmpty {
                    Button(holds.isEmpty ? "Check borrowing options" : "Check another card") { check(reference) }
                        .buttonStyle(.bordered)
                        .disabled(account.isBusy)
                } else {
                    ForEach(options) { option in optionRow(option) }
                    Button("Check again") { check(reference) }.disabled(account.isBusy)
                }
            }
            if cards.isEmpty || !account.failedAccountIDs.isEmpty {
                NavigationLink("Manage Libby accounts") { LibbyAccountView() }
            }
        }
        if let error { Text(error).font(.subheadline).foregroundStyle(.red) }
        if let notice = account.errorMessage, error != notice {
            Text(notice).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
        }
        Link("Open title in Libby", destination: reference.url)
    }

    @ViewBuilder private func optionRow(_ option: LibbyLendingOption) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(option.cardLabel).font(.subheadline.weight(.semibold))
            if option.action.canSubmit {
                if option.action.isBorrow && downloads == nil {
                    Text("Downloads are unavailable. Borrow in Libby instead.").font(.subheadline)
                } else if option.action.isBorrow && destination?.canReceiveNewAudio(in: store, option: option) != true {
                    Text("Check this book’s recording and files in your library before downloading.").font(.subheadline)
                } else {
                    Button(option.action.label) { selection = option }
                        .buttonStyle(.bordered)
                        .disabled(account.isBusy)
                        .accessibilityHint("Review \(option.confirmedTitle), \(option.confirmedLibrary), \(option.cardLabel)")
                }
            } else {
                Text(option.action.label).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
            }
        }
    }

    private func confirmation(_ option: LibbyLendingOption) -> String {
        var lines = [option.confirmedTitle, option.confirmedLibrary, option.cardLabel]
        if case .borrow(let period) = option.action {
            let units = period.amount == 1 ? String(period.units.dropLast()) : period.units
            lines.append("Loan period of \(period.amount) \(units)")
        }
        return lines.joined(separator: "\n")
    }

    private func clearOptions() {
        options = []
        selection = nil
        destination = nil
    }

    private func check(_ reference: LibbyTitleReference) {
        error = nil
        clearOptions()
        let target = LibbyLoanDestination(store: store, targetBookID: targetBookID, reference: reference)
        requests.start(operation: { try await account.lendingOptions(for: reference) }) { result in
            guard target.isCurrent(in: store) else { error = LibbyError.staleOperation.localizedDescription; return }
            switch result {
            case .success(let choices):
                destination = target
                options = choices
            case .failure(let failure):
                error = (failure as? LibbyError)?.localizedDescription ?? "Couldn’t check borrowing options. Try again."
            }
        }
    }

    private func confirm(_ selected: LibbyLendingOption) {
        guard submitting == nil, options.contains(selected), let destination,
              LibbyTitleReference(book) == selected.reference, destination.isCurrent(in: store),
              !selected.action.isBorrow || (downloads != nil && destination.canReceiveNewAudio(in: store, option: selected)) else {
            error = LibbyError.offerChanged.localizedDescription
            return
        }
        error = nil
        submitting = selected.action
        clearOptions()
        Task { @MainActor in
            defer { submitting = nil }
            do {
                let outcome = try await account.submitLending(selected) {
                    destination.isCurrent(in: store) &&
                        (!selected.action.isBorrow || destination.canReceiveNewAudio(in: store, option: selected))
                }
                switch outcome {
                case .held:
                    break // The newly synced hold, including its position, is shown in the row.
                case .borrowed(let loan):
                    do {
                        try destination.enqueue(loan: loan, store: store, account: account, downloads: downloads)
                    } catch {
                        self.error = "Loan confirmed. The download couldn’t start. Check Downloads or try again from your loans."
                    }
                }
            } catch {
                self.error = (error as? LibbyError)?.localizedDescription ?? "Libby couldn’t confirm this request. Refresh your loans."
            }
        }
    }
}
