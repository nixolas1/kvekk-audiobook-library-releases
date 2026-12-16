import Foundation
import CryptoKit

struct RatingOrigin: Codable {
    let id: String
    let record: String
    let priorFinished: Bool?
    let track: Int
    let position: Double
    let played: Date?
    let fingerprint: String
    var retain = false
    var ownsCompletion = true
}
struct RatingBookSnapshot {
    let id: String, title: String, author: String
    let addedAt: Date
    let portableData: Data
    let finished: Bool
    let track: Int
    let position: Double
    let played: Date?
    init(_ book: LibraryBook) {
        id = book.id; title = book.title; author = book.author; addedAt = book.addedAt; portableData = book.portableData
        finished = book.finished; track = book.trackIndex; position = book.positionSeconds; played = book.lastPlayedAt
    }
}
struct RatingBookChange { let before: RatingBookSnapshot?; let after: RatingBookSnapshot? }
struct RatingUndo {
    let workKey: String
    let event: UUID
    let priorFeedback: [String: JSONValue]?
    let priorOrigin: [RatingOrigin]?
    let priorVerdict: String?
    var changes: [RatingBookChange] = []
}
struct DiscoveryLocalState: Codable {
    var origins: [String: [RatingOrigin]] = [:]
    var events: [String: UUID] = [:]
}

extension LibraryStore {
    private func ratingLocal(_ state: StoredLibraryState) throws -> DiscoveryLocalState {
        try state.discoveryLocal.map { try JSONDecoder().decode(DiscoveryLocalState.self, from: $0) } ?? DiscoveryLocalState()
    }
    private func ratingFingerprint(_ book: LibraryBook) throws -> String {
        let encoder = JSONEncoder(); encoder.outputFormatting = .sortedKeys
        return SHA256.hash(data: try encoder.encode(Self.portableBook(book))).map { String(format: "%02x", $0) }.joined()
    }
    /// Independent saves/completion choices revoke the rating's removal/completion authority.
    func protectRatingRecord(_ book: LibraryBook, completion: Bool = false) throws {
        var state = try readState()
        try protectRatingRecords([book.id], completion: completion, state: &state)
        try writeState(state, save: false)
    }
    func protectRatingRecords(_ ids: Set<String>, completion: Bool = false, state: inout StoredLibraryState) throws {
        guard !ids.isEmpty, state.discoveryLocal != nil else { return }
        var local = try ratingLocal(state)
        for key in Array(local.origins.keys) {
            local.origins[key] = local.origins[key]?.map { origin in
                var value = origin
                if ids.contains(value.id) { value.retain = true; if completion { value.ownsCompletion = false } }
                return value
            }
        }
        state.discoveryLocal = try JSONEncoder().encode(local)
    }
    func invalidateRatingAuthority(workKey: String, state: inout StoredLibraryState) throws {
        var local = try ratingLocal(state)
        local.origins[workKey] = nil; local.events[workKey] = UUID()
        state.discoveryLocal = try JSONEncoder().encode(local)
    }
    func clearFinishedRatingIfOwned(workKey: String) throws -> Bool {
        let state = try readState(), local = try ratingLocal(state)
        guard local.origins[workKey] != nil,
              let row = discoveryFeedback.first(where: { $0.text("workKey") == workKey }),
              let source = SourceBook.decodePortableCatalogJSON(row.text("bookJson")) else { return false }
        _ = try rateFinishedBook(source, verdict: nil)
        return true
    }
    func retainForIndependentAction(bookID: String) throws {
        guard let book = books.first(where: { $0.id == bookID }) else { throw LibraryError.missingBook }
        do {
            try protectRatingRecord(book)
            book.promoteToLibrary()
            try context.save()
            didPersistState()
        } catch { context.rollback(); throw error }
    }
    /// A catalog detail can refer to a specific saved edition with a retained
    /// metadata partner. Do not apply that action to other editions of the work.
    private func catalogTargets(_ source: SourceBook, savedID: String?) throws -> [LibraryBook]? {
        guard let savedID else { return nil }
        guard let saved = books.first(where: { $0.id == savedID }),
              source.matchesDetailOffer(saved.sourceSeed) ||
                libraryCompanions[savedID].map({ source.matchesDetailOffer($0.sourceSeed) }) == true
        else { throw LibraryError.staleAttachment }
        if let partner = libraryCompanions[savedID] { return [saved, partner] }
        return [saved]
    }

    @discardableResult
    func rateFinishedBook(_ source: SourceBook, verdict: String?, explicitCompletion: Bool = false,
                          savedID: String? = nil) throws -> RatingUndo {
        guard verdict == nil || ["liked", "disliked"].contains(verdict!) else { throw SourceError.invalid("Choose liked or disliked.") }
        guard !source.sourceID.isEmpty, !source.bookID.isEmpty, !source.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw SourceError.invalid("This book has no discovery identity.") }
        let key = source.workKey
        var state = try readState(), local = try ratingLocal(state)
        var rows = state.portable["feedback"]?.array?.compactMap(\.object) ?? []
        let previous = rows.first { $0.text("workKey") == key }
        let previousOrigins = local.origins[key]
        let event = UUID()
        var undo = RatingUndo(workKey: key, event: event, priorFeedback: previous, priorOrigin: previousOrigins, priorVerdict: previous?.text("verdict"))
        do {
            if let verdict {
                // An existing ordinary thumb is not a read mark. Only an explicit
                // completion can promote it. Imported ratings keep their old behavior.
                if explicitCompletion || previous == nil || !["liked", "disliked"].contains(previous!.text("verdict")) {
                    var matched = try catalogTargets(source, savedID: savedID) ??
                        books.filter { $0.sourceSeed.workKey == key && source.matchesDetailOffer($0.sourceSeed) }
                    var added = false
                    if matched.isEmpty {
                        let book = Self.readStatusBook(source)
                        context.insert(book); matched = [book]; added = true
                    }
                    local.origins[key] = try matched.map { book in
                        if !added, book.finished, let prior = previousOrigins?.first(where: {
                            $0.id == book.id && $0.record == String(book.addedAt.timeIntervalSinceReferenceDate)
                        }) { return prior }
                        let before: Bool? = added ? nil : book.finished
                        let snapshot = added ? nil : RatingBookSnapshot(book)
                        book.finished = true
                        undo.changes.append(RatingBookChange(before: snapshot, after: RatingBookSnapshot(book)))
                        return RatingOrigin(id: book.id, record: String(book.addedAt.timeIntervalSinceReferenceDate), priorFinished: before, track: book.trackIndex, position: book.positionSeconds, played: book.lastPlayedAt, fingerprint: try ratingFingerprint(book))
                    }
                }
                rows.removeAll { $0.text("workKey") == key }
                rows.append(["workKey": .string(key), "bookJson": .string(try source.portableFeedbackJSON()), "verdict": .string(verdict), "updatedAt": .integer(Self.milliseconds(Date()))])
            } else {
                for origin in local.origins[key] ?? [] {
                    guard let book = books.first(where: { $0.id == origin.id }), String(book.addedAt.timeIntervalSinceReferenceDate) == origin.record else { continue }
                    let untouched = book.trackIndex == origin.track && book.positionSeconds == origin.position && book.lastPlayedAt == origin.played
                    let fingerprint = try ratingFingerprint(book)
                    let pristine = untouched && !origin.retain && origin.priorFinished == nil &&
                        canRemoveStatus(book, state: state) && fingerprint == origin.fingerprint
                    let before = RatingBookSnapshot(book)
                    if pristine { context.delete(book); undo.changes.append(RatingBookChange(before: before, after: nil)) }
                    else if untouched && origin.ownsCompletion && book.finished {
                        book.finished = origin.priorFinished ?? false
                        if !book.finished { book.promoteToLibrary() }
                        undo.changes.append(RatingBookChange(before: before, after: RatingBookSnapshot(book)))
                    }
                }
                rows.removeAll { $0.text("workKey") == key }
                // Keep origins as a conservative fence for Undo/independent acts after clear.
            }
            local.events[key] = event
            state.portable["feedback"] = .array(rows.map(JSONValue.object))
            state.discoveryLocal = try JSONEncoder().encode(local)
            try writeState(state, save: false); try context.save(); try reload(); didPersistState()
            return undo
        } catch { context.rollback(); throw error }
    }
    func markSeriesReadWithUndo(_ selected: [SourceBook]) throws -> RatingUndo {
        try updateCatalogRead(selected, finished: true, scopedToSeries: true)
    }
    func setCatalogReadWithUndo(_ source: SourceBook, finished: Bool, savedID: String? = nil) throws -> RatingUndo {
        try updateCatalogRead([source], finished: finished, scopedToSeries: false, savedID: savedID)
    }
    private func canRemoveStatus(_ book: LibraryBook, state: StoredLibraryState) -> Bool {
        book.isReadStatusOnly && book.tracks.isEmpty && book.audioDirectory == nil &&
        book.lastPlayedAt == nil && book.positionSeconds == 0 && book.trackIndex == 0 &&
        (state.ownedAudioDirectories[book.id] ?? []).isEmpty && !state.pendingAudioImports.values.contains(book.id) &&
        listIDs(for: book.id).isEmpty && !state.history.contains { $0.bookID == book.id } &&
        !(state.portable["bookmarks"]?.array ?? []).contains { $0.object?.text("bookId") == book.id }
    }
    private func updateCatalogRead(_ selected: [SourceBook], finished: Bool, scopedToSeries: Bool, savedID: String? = nil) throws -> RatingUndo {
        guard selected.allSatisfy({ !$0.sourceID.isEmpty && !$0.bookID.isEmpty && !$0.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) else {
            throw BackupError.invalid("Selected books need a source, book ID and title.")
        }
        var state = try readState()
        let key = "series-read:" + UUID().uuidString, event = UUID()
        var undo = RatingUndo(workKey: key, event: event, priorFeedback: nil, priorOrigin: nil, priorVerdict: nil)
        var origins: [RatingOrigin] = []
        var touched = Set<String>()
        do {
            var known = Dictionary(grouping: books, by: { $0.sourceSeed.workKey })
            for source in selected {
                let work = source.workKey
                var matched = try catalogTargets(source, savedID: savedID) ?? (known[work] ?? []).filter { book in
                    let saved = book.sourceSeed
                    if scopedToSeries {
                        let a = LibraryPresentation.seriesKey(saved), b = LibraryPresentation.seriesKey(source)
                        if !a.isEmpty && !b.isEmpty && a != b { return false }
                    }
                    return source.matchesDetailOffer(saved)
                }
                let added = matched.isEmpty
                if added && finished {
                    let book = Self.readStatusBook(source)
                    context.insert(book); known[work, default: []].append(book); matched = [book]
                }
                for book in matched where touched.insert(book.id).inserted {
                    let before = added ? nil : RatingBookSnapshot(book)
                    if !finished && canRemoveStatus(book, state: state) {
                        undo.changes.append(RatingBookChange(before: before, after: nil))
                        context.delete(book)
                        continue
                    }
                    if !finished { book.promoteToLibrary() }
                    book.finished = finished
                    undo.changes.append(RatingBookChange(before: before, after: RatingBookSnapshot(book)))
                    origins.append(RatingOrigin(id: book.id, record: String(book.addedAt.timeIntervalSinceReferenceDate), priorFinished: before?.finished, track: book.trackIndex, position: book.positionSeconds, played: book.lastPlayedAt, fingerprint: try ratingFingerprint(book)))
                }
            }
            try protectRatingRecords(touched, completion: true, state: &state)
            var local = try ratingLocal(state)
            local.origins[key] = origins; local.events[key] = event
            state.discoveryLocal = try JSONEncoder().encode(local)
            try writeState(state, save: false); try context.save(); try reload(); didPersistState()
            return undo
        } catch { context.rollback(); throw error }
    }
    func undoFinishedRating(_ undo: RatingUndo, source: SourceBook) throws {
        guard source.workKey == undo.workKey else { return }
        try undoDiscoveryMutation(undo)
    }
    func undoDiscoveryMutation(_ undo: RatingUndo) throws {
        var state = try readState(), local = try ratingLocal(state)
        guard local.events[undo.workKey] == undo.event else { return }
        do {
            for change in undo.changes.reversed() {
                guard let snapshot = change.after ?? change.before else { continue }
                let origin = local.origins[undo.workKey]?.first { $0.id == snapshot.id }
                let current = books.first { $0.id == snapshot.id }
                if let current, let after = change.after {
                    guard current.addedAt == after.addedAt else { continue }
                    let unchanged = current.trackIndex == after.track && current.positionSeconds == after.position && current.lastPlayedAt == after.played
                    if change.before == nil, let origin, unchanged, !origin.retain, canRemoveStatus(current, state: state),
                       try ratingFingerprint(current) == origin.fingerprint { context.delete(current) }
                    else if unchanged, origin?.ownsCompletion != false, current.finished == after.finished {
                        current.finished = change.before?.finished ?? false
                        if !current.finished { current.promoteToLibrary() }
                    }
                } else if current == nil, change.after == nil, let before = change.before, origin?.retain != true,
                          !books.contains(where: { $0.sourceSeed.workKey == undo.workKey }) {
                    let restored = LibraryBook(id: before.id, title: before.title, author: before.author)
                    restored.addedAt = before.addedAt; restored.portableData = before.portableData
                    restored.finished = before.finished; restored.trackIndex = before.track
                    restored.positionSeconds = before.position; restored.lastPlayedAt = before.played
                    guard !books.contains(where: { $0.sourceSeed.workKey == restored.sourceSeed.workKey &&
                        $0.sourceSeed.matchesDetailOffer(restored.sourceSeed) }) else { continue }
                    context.insert(restored)
                }
            }
            var rows = state.portable["feedback"]?.array?.compactMap(\.object) ?? []
            rows.removeAll { $0.text("workKey") == undo.workKey }
            if let previous = undo.priorFeedback { rows.append(previous) }
            // Preserve independent-action fences gained since the original operation.
            if let prior = undo.priorOrigin {
                local.origins[undo.workKey] = prior.map { value in
                    var value = value
                    if let fence = local.origins[undo.workKey]?.first(where: { $0.id == value.id }) {
                        value.retain = value.retain || fence.retain; value.ownsCompletion = value.ownsCompletion && fence.ownsCompletion
                    }
                    return value
                }
            } else { local.origins[undo.workKey] = nil }
            local.events[undo.workKey] = UUID()
            state.portable["feedback"] = .array(rows.map(JSONValue.object))
            state.discoveryLocal = try JSONEncoder().encode(local)
            try writeState(state, save: false); try context.save(); try reload(); didPersistState()
        } catch { context.rollback(); throw error }
    }
}
