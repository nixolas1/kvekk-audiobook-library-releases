import Foundation

extension LibraryStore {
    /// Metadata-only local entry. Acquisition provider authority belongs to its local download job.
    func createLocalBook(title: String, author: String = "Unknown author") throws -> LibraryBook {
        let title = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty, title.utf8.count <= 10_000 else { throw BackupError.invalid("Enter a title for this audiobook.") }
        let book = LibraryBook(title: title, author: author)
        context.insert(book)
        do { try context.save() } catch { context.rollback(); throw error }
        try reload(); return book
    }
}
