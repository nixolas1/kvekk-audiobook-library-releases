import Foundation

/// One provider row, with independent actions and facts for its selected edition.
struct RecordingComparison: Identifiable, Equatable, Sendable {
    let id: String
    let editions: [SourceBook]
    let selected: SourceBook

    static func groups(_ offers: [SourceBook], selections: [String: String]) -> [Self] {
        var seen = Set<String>(), order: [String] = [], grouped: [String: [SourceBook]] = [:]
        for book in offers where !NativeSourceProviders.isHidden(book.sourceID) && seen.insert(book.recordingID).inserted {
            if grouped[book.sourceID] == nil { order.append(book.sourceID) }
            grouped[book.sourceID, default: []].append(book)
        }
        return order.compactMap { id in
            guard let editions = grouped[id], let first = editions.first else { return nil }
            let selected = editions.first { $0.recordingID == selections[id] } ?? first
            return Self(id: id, editions: editions, selected: selected)
        }
    }

    struct Saved: Sendable {
        let id: String
        let book: SourceBook
        let acceptsAudio: Bool
    }

    /// Opening a catalog recording can find the exact saved copy or a unique
    /// empty metadata destination. A similar title alone must never select local audio.
    static func savedID(for seed: SourceBook, alternatives: [SourceBook], in saved: [Saved]) throws -> String? {
        var primary: [String] = [], matching: [String] = [], empty: [String] = []
        let alternatives = Set(alternatives.filter {
            (!$0.isAudibleRecording || $0.recordingMarketplace != nil) && seed.matchesDetailOffer($0)
        }.map(\.recordingID))
        for record in saved {
            try Task.checkCancellation()
            let book = record.book
            if book.isAudibleRecording && book.recordingMarketplace == nil { continue }
            if book.recordingID == seed.recordingID { primary.append(record.id) }
            else if alternatives.contains(book.recordingID) { matching.append(record.id) }
            else if record.acceptsAudio, book.sourceID != seed.sourceID,
                    !(book.isAudibleRecording && seed.isAudibleRecording),
                    LibraryListIdentity.compatible(book, seed) { empty.append(record.id) }
        }
        for ids in [primary, matching, empty] where !ids.isEmpty { return ids.count == 1 ? ids.first : nil }
        return nil
    }

    static func primary(in groups: [Self], alreadyPlayable: Bool, hasTransfer: Bool,
                        eligible: (SourceBook) -> Bool) -> SourceBook? {
        guard !alreadyPlayable, !hasTransfer else { return nil }
        return groups.map(\.selected).first { !ReleaseDatePresentation.upcoming($0.releaseDate) && eligible($0) }
    }

    static func confirmedAudible(_ book: SourceBook, signedIn: Bool, market: String, library: [AudibleLibraryItem]) -> Bool {
        guard signedIn, book.isAudibleRecording, book.recordingMarketplace == market,
              let entry = library.first(where: { $0.id == book.bookID }) else { return false }
        return entry.isPlayable != false && !ReleaseDatePresentation.upcoming(entry.releaseDate)
    }

    static func samples(seed: SourceBook, offers: [SourceBook], enabled: Set<String>) -> [SourceBook] {
        let primary = offers.first(where: { $0.recordingID == seed.recordingID }) ?? seed.catalogRecording
        var seen = Set<String>()
        return ([primary] + offers).filter {
            enabled.contains($0.sourceID) && $0.validatedSample != nil && seen.insert($0.recordingID).inserted
        }
    }
}

extension SourceBook {
    /// Normalize the account-only alias solely for a public catalog lookup.
    var catalogRecording: SourceBook {
        guard isAudibleRecording && sourceID != AudibleCatalog.sourceID else { return self }
        return combining(self, source: AudibleCatalog.sourceID)
    }

    /// Detail responses may fill missing facts, never replace another market's or edition's facts.
    func withDetails(_ details: SourceBook?) -> SourceBook {
        guard let details, details.sourceID == sourceID, details.recordingID == recordingID else { return self }
        return combining(details, source: sourceID)
    }

    private func combining(_ detail: SourceBook, source: String) -> SourceBook {
        SourceBook(sourceID: source, bookID: bookID, title: title, author: author,
            summary: detail.summary.isEmpty ? summary : detail.summary, coverURL: detail.coverURL ?? coverURL,
            series: detail.series ?? series, narrator: detail.narrator ?? narrator, releaseDate: detail.releaseDate ?? releaseDate,
            durationSeconds: detail.durationSeconds.isFinite && detail.durationSeconds > 0 ? detail.durationSeconds : durationSeconds,
            sizeBytes: detail.sizeBytes > 0 ? detail.sizeBytes : sizeBytes, price: detail.price ?? price,
            availability: detail.availability ?? availability, tags: detail.tags.isEmpty ? tags : detail.tags,
            audibleRating: detail.audibleRating ?? audibleRating, audibleRatingCount: detail.audibleRatingCount ?? audibleRatingCount,
            audioURL: detail.audioURL ?? audioURL, audioKind: detail.audioKind ?? audioKind, sourceMarketplace: recordingMarketplace,
            sourceURL: detail.sourceURL ?? sourceURL, language: detail.language ?? language,
            uploadDate: detail.uploadDate ?? uploadDate, seeders: detail.seeders ?? seeders, isbn: detail.isbn ?? isbn,
            goodreadsRating: detail.goodreadsRating ?? goodreadsRating, goodreadsRatingCount: detail.goodreadsRatingCount ?? goodreadsRatingCount,
            goodreadsURL: detail.goodreadsURL ?? goodreadsURL, audibleURL: detail.audibleURL ?? audibleURL,
            sampleURL: detail.sampleURL ?? sampleURL)
    }

    var validatedSample: URL? {
        guard let raw = sampleURL, let url = URL(string: raw), url.query == nil, let host = url.host,
              (try? SourceURLPolicy.validate(url, hosts: [host])) != nil else { return nil }
        let path = url.path(percentEncoded: true)
        switch sourceID {
        case "audible", "audible.catalog", "audible.owned":
            guard host == "samples.audible.com", path.hasSuffix("_sample.mp3") else { return nil }
        case "librofm":
            guard host == "samples.libro.fm", bookID.range(of: #"^\d{13}$"#, options: .regularExpression) != nil,
                  ["/\(bookID)_sample.m4a", "/\(bookID)_sample.mp3"].contains(path) else { return nil }
        case "downpour":
            guard DownpourCatalog.product(bookID) != nil, DownpourCatalog.sample(raw) != nil else { return nil }
        case "kobo":
            guard host == "cdn.kobo.com", ["mp3", "m4a"].contains(url.pathExtension.lowercased()),
                  path.range(of: #"(?i)(^|[/_-])(sample|preview)([./_-]|$)"#, options: .regularExpression) != nil else { return nil }
        default: return nil
        }
        return url
    }
}

/// Presentation only. Preserve real paragraphs and split long legacy descriptions at sentence boundaries.
enum RecordingSummary {
    static func paragraphs(_ raw: String) -> String {
        let source = String(raw.prefix(80_000)).replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .replacingOccurrences(of: #"(?i)</?(?:p|div|br|li)\b[^>]*>"#, with: "\n\n", options: .regularExpression)
            .replacingOccurrences(of: #"\n[ \t]*\n+"#, with: "\n\n", options: .regularExpression)
        let paragraphs = source.components(separatedBy: "\n\n").map { sourceText($0) }.filter { !$0.isEmpty }
        return String(paragraphs.joined(separator: "\n\n").prefix(20_000))
    }
    static func readable(_ raw: String) -> String {
        let text = paragraphs(raw)
        guard text.utf16.count >= 600, !text.contains("\n\n") else { return text }
        var start = text.startIndex, result: [String] = []
        text.enumerateSubstrings(in: text.startIndex..<text.endIndex, options: [.bySentences, .substringNotRequired]) { _, range, _, _ in
            guard text[start..<range.upperBound].utf16.count >= 450, text[range.upperBound...].utf16.count >= 140 else { return }
            result.append(String(text[start..<range.upperBound]).trimmingCharacters(in: .whitespacesAndNewlines))
            start = range.upperBound
        }
        result.append(String(text[start...]).trimmingCharacters(in: .whitespacesAndNewlines))
        return result.joined(separator: "\n\n")
    }
}
