import Foundation
import SwiftData

extension LibraryStore {
    var libraryLists: [LibraryList] { listInventory.lists }
    var selectedLibraryListID: String? { listInventory.layout.selection }

    /// Display a legacy metadata save and its unique matching download once. Both records
    /// remain available by ID to playback, history, downloads, bookmarks, and backup.
    var presentedLibraryBooks: [LibraryBook] {
        guard !libraryCompanions.isEmpty else { return books }
        return books.filter { book in
            guard let other = libraryCompanions[book.id] else { return true }
            if !book.tracks.isEmpty || book.audioDirectory != nil { return true }
            if !other.tracks.isEmpty || other.audioDirectory != nil { return false }
            if book.isReadStatusOnly != other.isReadStatusOnly { return !book.isReadStatusOnly }
            return book.sourceID != "audiobookbay"
        }
    }

    func libraryFinished(_ book: LibraryBook) -> Bool {
        book.finished || libraryCompanions[book.id]?.finished == true
    }

    /// Choose the last listen before checking availability. Finishing or removing
    /// its audio must never bring an older recording back into the player.
    func lastListenToRestore(competingDestination: Bool = false) -> LibraryBook? {
        guard !competingDestination,
              let last = books.lazy.filter({ ($0.lastPlayedAt?.timeIntervalSince1970 ?? 0) > 0 }).max(by: {
                  let a = $0.lastPlayedAt ?? .distantPast, b = $1.lastPlayedAt ?? .distantPast
                  return a == b ? $0.id < $1.id : a < b
              }), !libraryFinished(last) else { return nil }
        if hasAudio(last) { return last }
        guard let companion = libraryCompanions[last.id], hasAudio(companion) else { return nil }
        return companion
    }

    func libraryCoverURL(_ book: LibraryBook) -> String? {
        book.coverURL ?? libraryCompanions[book.id]?.coverURL
    }

    func listIDs(for bookID: String) -> Set<String> {
        listInventory.ids(for: bookID, aliases: listAliases)
    }

    func selectLibraryList(_ id: String?) throws {
        try changeLists { index in
            if let id, id != LibraryList.unfiled.id, !index.lists.contains(where: { $0.id == id }) {
                throw LibraryListError.removed
            }
            index.layout.selection = id
            return []
        }
    }

    @discardableResult
    func createLibraryList(name: String) throws -> LibraryList {
        let list = try newList(name: name)
        try changeLists { index in
            index.lists.append(list)
            return []
        }
        return list
    }

    @discardableResult
    func createLibraryList(name: String, bookIDs: Set<String>) throws -> LibraryList {
        guard !bookIDs.isEmpty else { throw BackupError.invalid("Choose at least one book for this list.") }
        let list = try newList(name: name)
        let members = try memberIDs(bookIDs)
        try changeLists { index in
            index.lists.append(list)
            for id in members { index.memberships[id, default: []].insert(list.id) }
            return members
        }
        return list
    }

    func renameLibraryList(id: String, name: String) throws {
        let normalized = try LibraryList.normalizedName(name)
        try changeLists { index in
            guard let position = index.lists.firstIndex(where: { $0.id == id }) else { throw LibraryListError.removed }
            index.lists[position].name = normalized
            return []
        }
    }

    func deleteLibraryList(id: String) throws {
        try changeLists { index in
            guard index.lists.contains(where: { $0.id == id }) else { throw LibraryListError.removed }
            index.lists.removeAll { $0.id == id }
            for key in Array(index.memberships.keys) {
                index.memberships[key]?.remove(id)
                if index.memberships[key]?.isEmpty == true { index.memberships[key] = nil }
            }
            index.layout.rows.removeAll { $0 == id }
            index.layout.books[id] = nil
            if index.layout.selection == id { index.layout.selection = nil }
            return []
        }
    }

    /// Commit draft lists and the selection together. Cancelling the picker creates nothing.
    func setBookLists(bookID: String, listIDs: Set<String>, creating names: [String] = []) throws {
        let members = try memberIDs([bookID])
        let additions = try names.map { try newList(name: $0) }
        try changeLists { index in
            guard listIDs.isSubset(of: Set(index.lists.map(\.id))) else { throw LibraryListError.removed }
            index.lists += additions
            let ids = listIDs.union(additions.map(\.id))
            for member in members { index.memberships[member] = ids.isEmpty ? nil : ids }
            return ids.isEmpty ? [] : members
        }
    }

    /// The source, destination, and insertion slot are checked against live data at drop time.
    /// A drag preview never writes state, so cancellation leaves every shelf exactly as it was.
    func moveLibraryBook(_ bookID: String, from: String, to: String, before targetID: String? = nil) throws {
        let members = try memberIDs([bookID])
        try changeLists { index in
            let unfiled = LibraryList.unfiled.id
            guard index.contains(bookID: bookID, in: from, aliases: listAliases) else { throw LibraryListError.staleMove }
            guard to == unfiled || index.lists.contains(where: { $0.id == to }) else { throw LibraryListError.removed }
            if let targetID {
                if members.contains(targetID) && from == to { return [] }
                guard books.contains(where: { $0.id == targetID }),
                      index.contains(bookID: targetID, in: to, aliases: listAliases) else { throw LibraryListError.staleMove }
            }
            if from != to {
                var selected = index.ids(for: bookID, aliases: listAliases)
                selected.remove(from)
                if to == unfiled {
                    guard selected.isEmpty else { throw LibraryListError.stillFiled }
                } else { selected.insert(to) }
                for id in members { index.memberships[id] = selected.isEmpty ? nil : selected }
                index.layout.books[from]?.removeAll { members.contains($0) }
            }
            let full = books.compactMap { index.contains(bookID: $0.id, in: to, aliases: listAliases) ? $0.id : nil }
            var order = LibraryListLayout.mergedOrder(saved: index.layout.books[to] ?? [], all: full, visible: [])
            order.removeAll { $0 == bookID }
            let destination = targetID.flatMap { order.firstIndex(of: $0) } ?? order.endIndex
            order.insert(bookID, at: destination)
            index.layout.books[to] = order
            return from != to && to != unfiled ? members : []
        }
    }

    func orderLibraryShelves(_ visible: [String]) throws {
        try changeLists { index in
            let all = index.lists.map(\.id) + [LibraryList.unfiled.id]
            index.layout.rows = LibraryListLayout.mergedOrder(saved: index.layout.rows, all: all, visible: visible)
            return []
        }
    }

    func orderLibraryBooks(_ visible: [String], in listID: String) throws {
        try changeLists { index in
            guard listID == LibraryList.unfiled.id || index.lists.contains(where: { $0.id == listID }) else {
                throw LibraryListError.removed
            }
            let all = books.compactMap { index.contains(bookID: $0.id, in: listID, aliases: listAliases) ? $0.id : nil }
            guard Set(visible).isSubset(of: Set(all)) else { throw LibraryListError.staleMove }
            index.layout.books[listID] = LibraryListLayout.mergedOrder(saved: index.layout.books[listID] ?? [], all: all, visible: visible)
            return []
        }
    }

    private func newList(name: String) throws -> LibraryList {
        LibraryList(id: UUID().uuidString, name: try LibraryList.normalizedName(name), createdAt: Self.milliseconds(Date()))
    }

    private func memberIDs(_ ids: Set<String>) throws -> Set<String> {
        guard ids.isSubset(of: Set(books.map(\.id))) else { throw LibraryError.missingBook }
        return ids.union(ids.compactMap { listAliases[$0] })
    }

    /// SwiftData saves the book promotions, rating fences and all membership changes in one transaction.
    private func changeLists(_ edit: (inout LibraryListInventory) throws -> Set<String>) throws {
        var state = try readState()
        var index = try LibraryListInventory(portable: state.portable, bookIDs: Set(books.map(\.id)), local: state.listLayout)
        let promote = try edit(&index)
        try index.write(to: &state.portable)
        state.listLayout = index.layout
        try protectRatingRecords(promote, state: &state)
        do {
            for book in books where promote.contains(book.id) { book.promoteToLibrary() }
            try writeState(state, save: false)
            try context.save()
            listInventory = index
            if !index.lists.isEmpty { frogRewards?.earn(.firstList) }
            didPersistState()
        } catch { context.rollback(); throw error }
    }

    func setLibraryFinished(_ book: LibraryBook, _ finished: Bool) throws {
        try requireCurrent(book)
        let ids = try memberIDs([book.id])
        var state = try readState()
        try protectRatingRecords(ids, completion: true, state: &state)
        do {
            for row in books where ids.contains(row.id) {
                if !finished { row.promoteToLibrary() }
                row.finished = finished
            }
            try writeState(state, save: false)
            try context.save()
            didPersistState()
        } catch { context.rollback(); throw error }
    }

    /// The caller must first stop playback and settle download producers. Keep audio and settings.
    func removeLibraryData() throws {
        var state = try readState()
        guard !isImporting, state.pendingAudioImports.isEmpty else { throw LibraryError.importBusy }
        for key in ["bookmarks", "follows", "feedback", "lists", "listMemberships", "interestedBooks"] {
            state.portable[key] = .array([])
        }
        state.history = []
        state.listLayout = nil
        state.ownedAudioDirectories = [:]
        state.acquisitionSources = [:]
        state.discoveryLocal = nil
        do {
            for book in books { context.delete(book) }
            try writeState(state, save: false)
            try context.save()
            didRemoveLibraryData()
        } catch { context.rollback(); throw error }
        try reload()
    }
}

enum LibraryListError: LocalizedError {
    case removed, staleMove, stillFiled
    var errorDescription: String? {
        switch self {
        case .removed: return "This list was removed. Choose another list."
        case .staleMove: return "This shelf changed. Choose the book again."
        case .stillFiled: return "Remove this book from its other lists before moving it to Default."
        }
    }
}
