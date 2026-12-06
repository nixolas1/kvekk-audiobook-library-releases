import Foundation

@MainActor enum AudibleDownloadAdapter {
    static func plan(book: LibraryBook, store: LibraryStore, account: AudibleAccountService, alternate: Bool = false) async throws -> DownloadPlan {
        guard ["audible", "audible.owned"].contains(book.sourceID ?? ""), let asin = book.sourceBookID,
              account.isSignedIn else { throw DownloadFailure.invalid("Sign in to the matching Audible account first.") }
        let market: String
        if let recorded = book.sourceMarketplace {
            market = recorded
        } else {
            guard account.library.contains(where: { $0.id == asin }) else {
                throw DownloadFailure.invalid("Refresh your Audible library and select this owned title to confirm its marketplace.")
            }
            market = account.market.id
            try store.setSourceMarketplace(bookID: book.id, marketplace: market)
        }
        return try await plan(asin: asin, title: book.title, market: market, account: account, alternate: alternate)
    }
    /// Selected-recording authorization is independent of the destination library identity.
    static func plan(offer: SourceBook, account: AudibleAccountService, alternate: Bool = false) async throws -> DownloadPlan {
        guard ["audible", "audible.owned"].contains(offer.sourceID), account.isSignedIn,
              offer.sourceMarketplace == account.market.id,
              account.library.contains(where: { $0.id == offer.bookID }) else {
            throw DownloadFailure.invalid("Refresh the matching Audible account library to confirm ownership of this recording.")
        }
        return try await plan(asin: offer.bookID, title: offer.title, market: account.market.id, account: account, alternate: alternate)
    }
    private static func plan(asin: String, title: String, market: String, account: AudibleAccountService, alternate: Bool) async throws -> DownloadPlan {
        let metadataChapters = try await account.chapters(asin: asin, marketID: market)
        let outcome: AudibleLicenseOutcome
        if alternate { outcome = try await account.downloadAlternateAAX(asin: asin, marketID: market) }
        else { outcome = try await account.downloadLicense(asin: asin, marketID: market) }
        switch outcome {
        case .denied:
            throw DownloadFailure.invalid("Audible declined this download. Your account and saved book were kept. " + (account.lastLicenseDiagnostic?.summary ?? "No structured reason was provided."))
        case .unsupported(let reason):
            let diagnostic = account.lastLegacyDiagnostic.map { " " + $0.summary } ?? ""
            throw DownloadFailure.invalid(reason + diagnostic)
        case .ready(let license):
            guard let host = license.downloadURL.host, license.downloadURL.scheme == "https" else {
                throw DownloadFailure.invalid("Audible returned an invalid download address.")
            }
            let chapters = license.chapters.isEmpty ? metadataChapters : license.chapters
            let preparation: ProtectedAudioPreparation?
            switch license.protection {
            case .none: preparation = nil
            case .aax(let activationBytes): preparation = .aax(activationBytes: activationBytes)
            case .aaxc(let key, let iv): preparation = .aaxc(key: key, iv: iv)
            }
            return DownloadPlan(files: [DownloadFile(url: license.downloadURL,
                filename: asin + "." + license.fileExtension, title: title, preparation: preparation,
                chapters: chapters.map { ProtectedAudioChapter(title: $0.title, startSeconds: $0.startSeconds, durationSeconds: $0.durationSeconds) })],
                allowedHosts: [host.lowercased()])
        }
    }
}
