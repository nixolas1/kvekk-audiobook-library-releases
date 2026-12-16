import Foundation

extension LibraryStore {
    func setSourceMarketplace(bookID: String, marketplace: String) throws {
        let market = marketplace.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard (2...12).contains(market.utf8.count), market.utf8.allSatisfy({ (97...122).contains($0) || (48...57).contains($0) }) else {
            throw BackupError.invalid("Choose the authenticated account marketplace for this recording.")
        }
        guard let book = books.first(where: { $0.id == bookID }) else { throw LibraryError.missingBook }
        book.sourceMarketplace = market
        do { try context.save() } catch { context.rollback(); throw error }
    }

    var follows: [LibraryFollow] {
        ((try? readState().portable["follows"]?.array) ?? []).compactMap { value in
            guard let row = value.object else { return nil }
            return LibraryFollow(kind: row.text("kind"), name: row.text("name"))
        }
    }
    func follow(kind: String, name: String) throws {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard ["author", "series"].contains(kind), !name.isEmpty else { throw BackupError.invalid("Choose an author or series to follow.") }
        var state = try readState(), rows = try readState().portable["follows"]?.array ?? []
        if !rows.contains(where: { $0.object?.text("kind") == kind && $0.object?.text("name") == name }) {
            rows.append(.object(["kind": .string(kind), "name": .string(name)]))
        }
        state.portable["follows"] = .array(rows); try writeState(state)
    }
    func unfollow(kind: String, name: String) throws {
        var state = try readState()
        state.portable["follows"] = .array((state.portable["follows"]?.array ?? []).filter { !($0.object?.text("kind") == kind && $0.object?.text("name") == name) })
        try writeState(state)
    }
    func setFeedback(workKey: String, bookJSON: String, verdict: String) throws {
        guard !workKey.isEmpty else { throw BackupError.invalid("This recording has no discovery identity.") }
        var state = try readState()
        try invalidateRatingAuthority(workKey: workKey, state: &state)
        var rows = (state.portable["feedback"]?.array ?? []).filter { $0.object?.text("workKey") != workKey }
        rows.append(PortableBackup.sanitize(.object(["workKey": .string(workKey), "bookJson": .string(bookJSON), "verdict": .string(verdict), "updatedAt": .integer(Self.milliseconds(Date()))])))
        state.portable["feedback"] = .array(rows); try writeState(state)
    }
    func clearFeedback(workKey: String) throws {
        if try clearFinishedRatingIfOwned(workKey: workKey) { return }
        var state = try readState()
        try invalidateRatingAuthority(workKey: workKey, state: &state)
        state.portable["feedback"] = .array((state.portable["feedback"]?.array ?? []).filter { $0.object?.text("workKey") != workKey })
        try writeState(state)
    }
    var discoveryFeedback: [[String: JSONValue]] { ((try? readState().portable["feedback"]?.array) ?? []).compactMap(\.object) }

    func bookmarks(for bookID: String) -> [LibraryBookmark] {
        ((try? readState().portable["bookmarks"]?.array) ?? []).compactMap { value -> LibraryBookmark? in
            guard let row = value.object, row.text("bookId") == bookID else { return nil }
            return LibraryBookmark(id: row.text("id"), bookID: bookID, title: row.text("title", default: "Bookmark"),
                trackIndex: Int(row.integer("trackIndex")), positionSeconds: Double(row.integer("positionMs")) / 1000,
                note: row.text("note"), createdAt: Date(timeIntervalSince1970: Double(row.integer("createdAt")) / 1000))
        }.sorted { ($0.trackIndex, $0.positionSeconds, $0.createdAt) < ($1.trackIndex, $1.positionSeconds, $1.createdAt) }
    }
    @discardableResult
    func addBookmark(bookID: String, trackIndex: Int, positionSeconds: Double, note: String = "", title: String = "Bookmark") throws -> LibraryBookmark {
        guard books.contains(where: { $0.id == bookID }), trackIndex >= 0, positionSeconds.isFinite, positionSeconds >= 0,
              title.count <= 10_000, note.count <= 100_000 else { throw BackupError.invalid("This bookmark has an invalid position or note.") }
        let cleanedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let title = cleanedTitle.isEmpty ? clockLabel(positionSeconds) : cleanedTitle
        let mark = LibraryBookmark(bookID: bookID, title: title, trackIndex: trackIndex, positionSeconds: positionSeconds, note: note)
        var state = try readState(), rows = try readState().portable["bookmarks"]?.array ?? []
        rows.append(.object(["id": .string(mark.id), "bookId": .string(bookID), "title": .string(title), "note": .string(note),
            "trackIndex": .integer(Int64(trackIndex)), "positionMs": .integer(Self.positionMilliseconds(positionSeconds)), "createdAt": .integer(Self.milliseconds(mark.createdAt))]))
        state.portable["bookmarks"] = .array(rows); try writeState(state)
        frogRewards?.earn(.firstBookmark)
        return mark
    }
    func removeBookmark(id: String) throws {
        var state = try readState()
        state.portable["bookmarks"] = .array((state.portable["bookmarks"]?.array ?? []).filter { $0.object?.text("id") != id })
        try writeState(state)
    }
    func updateBookmarkNote(id: String, note: String) throws {
        guard let mark = (try readState().portable["bookmarks"]?.array ?? []).compactMap(\.object).first(where: { $0.text("id") == id }) else { return }
        try updateBookmark(id: id, title: mark.text("title", default: "Bookmark"), note: note)
    }
    func updateBookmark(id: String, title: String, note: String) throws {
        guard title.count <= 10_000 else { throw BackupError.invalid("Choose a bookmark name shorter than 10,000 characters.") }
        guard note.count <= 100_000 else { throw BackupError.invalid("This note is too long.") }
        var state = try readState()
        state.portable["bookmarks"] = .array((state.portable["bookmarks"]?.array ?? []).map { value in
            guard var row = value.object, row.text("id") == id else { return value }
            let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
            row["title"] = .string(clean.isEmpty ? clockLabel(Double(row.integer("positionMs")) / 1000) : clean)
            row["note"] = .string(note); return .object(row)
        })
        try writeState(state)
    }
    func history(for bookID: String) -> [PlaybackHistoryEvent] {
        Array(((try? readState().history) ?? []).filter { $0.bookID == bookID }.reversed())
    }
    func recordHistory(event: PlaybackHistoryEvent) throws {
        guard books.contains(where: { $0.id == event.bookID }) else { return }
        func valid(_ location: PlaybackLocation) -> Bool {
            location.trackIndex >= 0 && location.positionSeconds.isFinite && location.positionSeconds >= 0
        }
        guard valid(event.location), event.before.map(valid) ?? true,
              event.occurredAt.timeIntervalSince1970.isFinite,
              event.remainingSeconds.map({ $0.isFinite && $0 >= 0 }) ?? true else {
            throw BackupError.invalid("This listening action has an invalid position.")
        }
        var state = try readState()
        state.history.removeAll { $0.id == event.id }
        state.history.append(event)
        state.history = Array(state.history.suffix(2_000))
        try writeState(state)
    }

    @discardableResult
    /// An explicit destination is never replaced by a newly saved source recording.
    func acquisitionTarget(for offer: SourceBook, targetBookID: String? = nil) throws -> LibraryBook {
        if let targetBookID {
            guard let target = books.first(where: { $0.id == targetBookID }) else { throw LibraryError.missingBook }
            guard SourceBook(libraryBook: target).matchesDetailOffer(offer), target.matchesRedownload(offer) else {
                throw SourceError.invalid("This recording does not match the selected book.")
            }
            try saveExistingRecording(target)
            return target
        }
        let market = offer.recordingMarketplace
        func sameMarket(_ candidate: LibraryBook) -> Bool {
            let seed = candidate.sourceSeed
            return !offer.isAudibleRecording || !seed.isAudibleRecording || seed.recordingMarketplace == market
        }
        let exact = books.first { $0.sourceID == offer.sourceID && $0.sourceBookID == offer.bookID && sameMarket($0) }
        if let exact, !exact.matchesRedownload(offer) {
            throw SourceError.invalid("This recording does not match the saved edition.")
        }
        if exact == nil {
            // Only an exact recording or an explicit target may replace a recording already on file.
            let matching = books.filter { book in
                guard sameMarket(book), book.canReceiveNewAudio, book.matchesRedownload(offer) else { return false }
                let seed = book.sourceSeed
                if (seed.isAudibleRecording && offer.sourceID == "audiobookbay") ||
                   (offer.isAudibleRecording && seed.sourceID == "audiobookbay") {
                    return LibraryListIdentity.compatible(seed, offer)
                }
                return seed.matchesDetailOffer(offer)
            }
            if matching.count == 1 { try saveExistingRecording(matching[0]); return matching[0] }
        }
        let saved = try saveCatalogBook(sourceID: offer.sourceID, sourceBookID: offer.bookID,
            title: offer.title, author: offer.author, summary: offer.summary, coverURL: offer.coverURL,
            series: offer.series, narrator: offer.narrator, releaseDate: offer.releaseDate,
            durationSeconds: offer.durationSeconds, sizeBytes: offer.sizeBytes, marketplace: market, matchMarketplace: offer.isAudibleRecording)
        if saved.sourceID == offer.sourceID, saved.sourceBookID == offer.bookID { try setSourceFacts(bookID: saved.id, from: offer) }
        if let market { try setSourceMarketplace(bookID: saved.id, marketplace: market) }
        return saved
    }

    func saveExistingRecording(_ book: LibraryBook) throws {
        try requireCurrent(book)
        do {
            try protectRatingRecord(book)
            book.promoteToLibrary()
            try context.save()
            didPersistState()
        } catch { context.rollback(); throw error }
    }

    func saveCatalogBook(sourceID: String, sourceBookID: String, title: String, author: String,
                         summary: String, coverURL: String?, series: String?, narrator: String?, releaseDate: String?,
                         durationSeconds: Double, sizeBytes: Int64, marketplace: String? = nil, matchMarketplace: Bool = false) throws -> LibraryBook {
        guard !sourceID.isEmpty, !sourceBookID.isEmpty, !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw BackupError.invalid("This source result has no recording identity or title.")
        }
        if let book = books.first(where: { $0.sourceID == sourceID && $0.sourceBookID == sourceBookID && (!matchMarketplace || $0.sourceSeed.recordingMarketplace == marketplace) }) {
            try protectRatingRecord(book)
            book.promoteToLibrary()
            // Same source recording only: fill omissions without replacing local audio/progress.
            if book.summary.isEmpty { book.summary = summary }
            if book.coverURL == nil { book.coverURL = coverURL }
            if book.series == nil { book.series = series }
            if book.narrator == nil { book.narrator = narrator }
            if book.releaseDate == nil { book.releaseDate = releaseDate }
            if book.recordingDurationSeconds <= 0 { book.recordingDurationSeconds = durationSeconds }
            if book.recordingSizeBytes <= 0 { book.recordingSizeBytes = sizeBytes }
            do { try context.save() } catch { context.rollback(); throw error }
            return book
        }
        let book = LibraryBook(title: title, author: author)
        book.sourceID = sourceID; book.sourceBookID = sourceBookID; book.summary = summary
        if let marketplace { book.sourceMarketplace = marketplace }
        book.coverURL = coverURL; book.series = series; book.narrator = narrator; book.releaseDate = releaseDate
        book.recordingDurationSeconds = durationSeconds; book.recordingSizeBytes = sizeBytes
        context.insert(book)
        do { try context.save() } catch { context.rollback(); throw error }
        try reload()
        return book
    }
}
