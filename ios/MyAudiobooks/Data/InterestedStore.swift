import Foundation

extension LibraryStore {
    /// Separate shortlist: no completion, taste, membership, or acquisition side effects.
    var interestedBooks: [SourceBook] {
        ((try? readState().portable["interestedBooks"]?.array) ?? []).compactMap { $0.string.flatMap(SourceBook.decodePortableCatalogJSON) }
    }
    func isInterested(_ book: SourceBook) -> Bool { interestedBooks.contains { $0.workKey == book.workKey } }
    func toggleInterested(_ book: SourceBook) throws {
        var state = try readState()
        var entries = interestedBooks
        if entries.contains(where: { $0.workKey == book.workKey }) { entries.removeAll { $0.workKey == book.workKey } }
        else { entries.insert(book, at: 0) }
        state.portable["interestedBooks"] = .array(try entries.prefix(2000).map { .string(try $0.portableFeedbackJSON()) })
        try writeState(state)
    }
}
