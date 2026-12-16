import Foundation

extension LibbyAccountService {
    /// Availability is requested on tap, never on every render of a comparison row.
    func lendingOptions(for reference: LibbyTitleReference) async throws -> [LibbyLendingOption] {
        guard isConnected else { throw LibbyError.notConnected }
        guard !isBusy else { throw LibbyError.busy }
        let token = begin(.checking)
        defer { finish(token) }
        return try await freshOptions(reference, token: token)
    }

    private func freshOptions(_ reference: LibbyTitleReference, token: UUID,
                              selected: LibbyLendingOption? = nil) async throws -> [LibbyLendingOption] {
        guard isSelected(reference) else { throw LibbyError.offerChanged }
        try await synchronize(token)
        try validate(token)
        let matching = cards.filter { $0.libraryKeys.contains(reference.libraryKey) }
        guard !matching.isEmpty else { throw failedAccountIDs.isEmpty ? LibbyError.noMatchingCards : LibbyError.syncFailed }
        let media = try await client.availability(for: reference)
        try validate(token)
        var options: [LibbyLendingOption] = []
        for card in matching {
            if let selected, selected.cardID != card.id || selected.accountID != card.accountID { continue }
            let borrowed = loans.contains { $0.cardID == card.id && $0.titleID == reference.titleID }
            let held = holds.contains { $0.card.id == card.id && $0.titleID == reference.titleID }
            let action: LibbyLendingAction
            if let decision = media.decision(for: card, borrowed: borrowed, held: held) {
                action = decision
            } else {
                let owner = try device(accountID: card.accountID, cardID: card.id)
                do {
                    let period = try await client.lendingPeriod(for: reference, card: card, device: owner)
                    action = period.map(LibbyLendingAction.borrow) ?? .blocked("Libby didn’t offer a loan period.")
                } catch is CancellationError { throw CancellationError() }
                catch { action = .blocked("Libby couldn’t check the loan period for this card.") }
                try validate(token)
            }
            options.append(LibbyLendingOption(reference: reference, accountID: card.accountID, cardID: card.id,
                cardLabel: cardLabel(card, among: matching), confirmedTitle: media.title,
                confirmedLibrary: card.libraryName ?? reference.libraryKey, websiteID: card.websiteID,
                reserveID: media.reserveID, action: action))
        }
        return options
    }

    /// Only an explicitly confirmed option can reach this method. Re-check every field and the
    /// caller's destination immediately before sending. Never repeat an ambiguous circulation POST.
    func submitLending(_ option: LibbyLendingOption, stillCurrent: @MainActor () -> Bool = { true }) async throws -> LibbyLendingOutcome {
        guard isConnected else { throw LibbyError.notConnected }
        guard !isBusy else { throw LibbyError.busy }
        guard option.action.canSubmit, stillCurrent() else { throw LibbyError.offerChanged }
        let token = begin(.submitting)
        defer { finish(token) }
        let fresh = try await freshOptions(option.reference, token: token, selected: option)
        guard fresh == [option] else { throw LibbyError.offerChanged }
        let body = try await client.lendingBody(option.action)
        try validate(token)
        guard stillCurrent(), isSelected(option.reference) else { throw LibbyError.staleOperation }
        let owner = try device(accountID: option.accountID, cardID: option.cardID)
        var rejection: Int?
        do { try await client.submit(option, body: body, device: owner) }
        catch is CancellationError { throw CancellationError() }
        catch let error as LibbyHTTPFailure { rejection = error.status }
        catch { /* A dropped response can still mean success. Confirm against the exact card below. */ }
        try validate(token)
        let borrow = option.action.isBorrow
        do { try await synchronize(token) }
        catch is CancellationError { throw CancellationError() }
        catch { throw LibbyError.unconfirmed(borrow) }
        try validate(token)
        guard stillCurrent(), !failedAccountIDs.contains(option.accountID) else { throw LibbyError.unconfirmed(borrow) }
        if borrow, let loan = loans.first(where: { option.matches($0) }) {
            _ = try authorizedIdentity(for: loan, generation: accountGeneration)
            return .borrowed(loan)
        }
        if !borrow, let hold = holds.first(where: { option.matches($0) }) { return .held(hold) }
        if let status = rejection, (400..<500).contains(status), status != 408, status != 429 {
            throw LibbyError.rejected(borrow, status)
        }
        throw LibbyError.unconfirmed(borrow)
    }

    func cardLabel(_ card: LibbyCard, among others: [LibbyCard]) -> String {
        if others.contains(where: { $0.id != card.id && $0.label == card.label }) {
            return "\(card.label) · …\(card.id.suffix(4))"
        }
        return card.label
    }
}
