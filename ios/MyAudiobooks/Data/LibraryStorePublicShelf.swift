import Foundation
import SharedCore

struct PublicShelfImportItem: Sendable {
    let sourceID: String
    let sourceBookID: String
    let title: String
    let author: String
    var summary: String = ""
    var coverURL: String? = nil
    var series: String? = nil
    var shelves: Set<String> = []
}
struct PublicShelfImportResult: Equatable, Sendable {
    let added: Int
    let alreadyPresent: Int
}

extension LibraryStore {
    /// A public shelf explicitly saves past-read records while retaining existing recording data.
    func importPublicShelf(items: [PublicShelfImportItem]) throws -> PublicShelfImportResult {
        guard items.count <= 10_000, items.allSatisfy({
            !$0.sourceID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            !$0.sourceBookID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            !$0.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        }) else { throw BackupError.invalid("Public shelf books need a source, book ID and title.") }
        struct Identity: Hashable { let source: String; let book: String }
        let rules = CatalogRules()
        var identities = Set(books.compactMap { book -> Identity? in
            guard let source = book.sourceID, !source.isEmpty, let id = book.sourceBookID, !id.isEmpty else { return nil }
            return Identity(source: source, book: id)
        })
        var works = Set(books.map { rules.workKey(sourceID: $0.sourceID ?? "", bookID: $0.sourceBookID ?? $0.id, title: $0.title, author: $0.author) })
        var additions: [LibraryBook] = []
        var imported = Set<String>()
        var alreadyPresent = 0
        for item in items {
            let identity = Identity(source: item.sourceID, book: item.sourceBookID)
            let work = rules.workKey(sourceID: item.sourceID, bookID: item.sourceBookID, title: item.title, author: item.author)
            imported.insert(work)
            if identities.contains(identity) || works.contains(work) { alreadyPresent += 1; continue }
            let book = LibraryBook(title: item.title, author: item.author)
            book.sourceID = item.sourceID; book.sourceBookID = item.sourceBookID
            book.summary = item.summary; book.coverURL = item.coverURL; book.series = item.series
            book.finished = item.shelves.contains { $0.caseInsensitiveCompare("read") == .orderedSame }
            additions.append(book); identities.insert(identity); works.insert(work)
        }
        let promotions = books.filter { $0.isReadStatusOnly && imported.contains($0.sourceSeed.workKey) }
        guard !additions.isEmpty || !promotions.isEmpty else { return PublicShelfImportResult(added: 0, alreadyPresent: alreadyPresent) }
        promotions.forEach { $0.promoteToLibrary() }
        additions.forEach { context.insert($0) }
        do { try context.save() } catch { context.rollback(); throw error }
        try reload()
        return PublicShelfImportResult(added: additions.count, alreadyPresent: alreadyPresent)
    }
}
