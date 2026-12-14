import Foundation
import SharedCore

extension LibraryStore {
    func feedback(for book: SourceBook) -> String? {
        discoveryFeedback.first { $0.text("workKey") == book.workKey }?.text("verdict")
    }
    func toggleFeedback(for book: SourceBook, verdict: String) throws {
        guard ["liked", "disliked", "hidden"].contains(verdict) else { return }
        if feedback(for: book) == verdict { try clearFeedback(workKey: book.workKey); return }
        let json = try book.portableFeedbackJSON()
        try setFeedback(workKey: book.workKey, bookJSON: json, verdict: verdict)
    }
    func setSourceFacts(bookID: String, from source: SourceBook) throws {
        guard let book = books.first(where: { $0.id == bookID }), book.sourceID == source.sourceID, book.sourceBookID == source.bookID else { throw LibraryError.missingBook }
        var fields = book.portableFields
        if !source.tags.isEmpty { fields["tags"] = .array(source.tags.map(JSONValue.string)) }
        if let value = source.sourceURL { fields["sourceUrl"] = .string(value) }
        if let value = source.language { fields["language"] = .string(value) }
        if let value = source.uploadDate { fields["uploadDate"] = .string(value) }
        if let value = source.seeders { fields["seeders"] = .integer(Int64(value)) }
        book.portableFields = fields
        do { try context.save() } catch { context.rollback(); throw error }
    }
}

extension SourceBook {
    init(library book: LibraryBook) {
        self.init(sourceID: book.sourceID ?? "local", bookID: book.sourceBookID ?? book.id, title: book.title, author: book.author,
            summary: book.summary, coverURL: book.coverURL, series: book.catalogSeries, narrator: book.narrator, releaseDate: book.releaseDate,
            durationSeconds: book.durationSeconds, sizeBytes: book.recordingSizeBytes, price: nil, availability: nil, tags: book.portableFields["tags"]?.array?.compactMap(\.string) ?? [],
            // Portable records are descriptive only; a locator must come from the package's own response.
            audioURL: nil, audioKind: nil, sourceURL: book.portableFields["sourceUrl"]?.string, language: book.portableFields["language"]?.string,
            uploadDate: book.portableFields["uploadDate"]?.string, seeders: book.portableFields["seeders"]?.int64.map { Int(clamping: $0) })
    }
}

extension SourceBook {
    static func decodePortableCatalogJSON(_ json: String) -> SourceBook? {
        guard let data = json.data(using: .utf8) else { return nil }
        if let native = try? JSONDecoder().decode(SourceBook.self, from: data) { return native }
        guard let row = try? JSONDecoder().decode([String: JSONValue].self, from: data),
              let source = row["sourceId"]?.string, let id = row["id"]?.string,
              let title = row["title"]?.string, !title.isEmpty else { return nil }
        var result = SourceBook(sourceID: source, bookID: id, title: title, author: row.text("author"), summary: row.text("description"),
            coverURL: row["coverUrl"]?.string, series: row["series"]?.string, narrator: row["narrator"]?.string,
            releaseDate: row["releaseDate"]?.string, durationSeconds: max(0, row["durationMs"]?.double ?? 0) / 1000,
            sizeBytes: max(0, row.integer("sizeBytes")), price: row["priceLabel"]?.string, availability: row["availabilityLabel"]?.string,
            tags: row["tags"]?.array?.compactMap(\.string) ?? [], sourceURL: row["sourceUrl"]?.string,
            language: row["language"]?.string, uploadDate: row["uploadDate"]?.string, seeders: row["seeders"]?.int64.map { Int(clamping: $0) })
        result.goodreadsRating = row["goodreadsRating"]?.double
        result.goodreadsRatingCount = row["goodreadsRatingCount"]?.int64.map { Int(clamping: $0) }
        result.audibleRating = row["audibleRating"]?.double
        result.audibleRatingCount = row["audibleRatingCount"]?.int64.map { Int(clamping: $0) }
        result.isbn = row["isbn"]?.string
        return result
    }
}

extension LibraryBook {
    var seriesOrdinal: Double? { SearchRanking.shared.seriesPosition(series: catalogSeries)?.doubleValue }
    var catalogSeries: String? {
        guard let series, SearchRanking.shared.seriesPosition(series: series) == nil,
              let position = portableFields["seriesPosition"]?.double ?? portableFields["seriesPosition"]?.string.flatMap(Double.init), position.isFinite, position > 0 else { return series }
        return series + " #" + String(format: "%g", position)
    }
}

extension SourceBook {
    func portableFeedbackJSON() throws -> String {
        let metadata: [String: Any] = ["sourceId": sourceID, "id": bookID, "title": title, "author": author,
            "description": summary, "tags": tags, "durationMs": Int64(min(max(durationSeconds.isFinite ? durationSeconds * 1000 : 0, 0), 9e15)), "sizeBytes": sizeBytes,
            "series": series as Any? ?? NSNull(), "coverUrl": coverURL as Any? ?? NSNull(),
            "narrator": narrator as Any? ?? NSNull(), "releaseDate": releaseDate as Any? ?? NSNull(), "language": language as Any? ?? NSNull(),
            "goodreadsRating": goodreadsRating as Any? ?? NSNull(), "goodreadsRatingCount": goodreadsRatingCount as Any? ?? NSNull(),
            "audibleRating": audibleRating as Any? ?? NSNull(), "audibleRatingCount": audibleRatingCount as Any? ?? NSNull(), "isbn": isbn as Any? ?? NSNull()]
        return String(decoding: try JSONSerialization.data(withJSONObject: metadata), as: UTF8.self)
    }
}
