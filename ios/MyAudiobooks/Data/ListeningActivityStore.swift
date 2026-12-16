import Foundation
import Observation
import SharedCore

/// One measured part of a session. The offset is the one in effect when the sound played.
/// Older ledgers lack both an offset and intervals. Their total belongs to the start hour only.
struct ListeningActivitySession: Codable, Identifiable, Equatable, Sendable {
    let id: UUID
    let bookID: String
    var title: String
    let startedAt: Date
    var endedAt: Date
    var seconds: Double
    var recordedOffset: Int? = nil
    var continuationOf: UUID? = nil
    var workKey: String? = nil

    var sessionID: UUID { continuationOf ?? id }
    func localTime(in zone: TimeZone) -> ListeningLocalTime {
        ListeningLocalTime(startedAt, offset: recordedOffset ?? zone.secondsFromGMT(for: startedAt))
    }
}

/// Only a renderer-confirmed natural end writes one of these. Library read flags are unrelated.
struct ListeningCompletion: Codable, Identifiable, Equatable, Sendable {
    let id: UUID // The finishing session. Duplicate callbacks cannot create another finish.
    let bookID: String
    let workKey: String
    let title: String
    let completedAt: Date
    let recordedOffset: Int
    var kind: String = "playback"
    var day: ListeningDay { ListeningDay(completedAt, offset: recordedOffset) }
}

@MainActor @Observable final class ListeningActivityStore {
    let frogRewards: FrogRewards
    private struct Ledger: Codable {
        var version: Int?
        var trackingSince: Date
        var enabled: Bool
        var sessions: [ListeningActivitySession]
        var completions: [ListeningCompletion]?
    }

    // Observers refresh at checkpoints, never on each renderer sample.
    @ObservationIgnored private(set) var sessions: [ListeningActivitySession] = []
    @ObservationIgnored private(set) var completions: [ListeningCompletion] = []
    private(set) var revision: UInt64 = 0
    private(set) var trackingSince: Date
    private(set) var enabled = true
    private(set) var errorMessage: String?
    private(set) var unreadableLedger = false
    @ObservationIgnored private let file: URL
    @ObservationIgnored private var dirty = false
    @ObservationIgnored private var lastPrunedDay: ListeningDay?
    @ObservationIgnored private var collectingSince: Date?
    @ObservationIgnored private var active: (selection: UUID?, book: String, title: String, author: String, work: String)?
    private static let maximumRows = 20_000
    private static let maximumBytes = 32 * 1024 * 1024
    static let retention: TimeInterval = 366 * 86_400 // Upper bound. Retention uses 12 calendar months.

    init(defaults: UserDefaults = .standard, root: URL? = nil, now: Date = Date(), timeZone: TimeZone = .current) {
        frogRewards = FrogRewards(defaults: defaults)
        let key = "listening.activity.scope.v1"
        let scope = defaults.string(forKey: key).flatMap(UUID.init(uuidString:)) ?? UUID()
        defaults.set(scope.uuidString, forKey: key)
        file = (root ?? URL.applicationSupportDirectory.appending(path: "ListeningActivity").appending(path: scope.uuidString)).appending(path: "activity.json")
        trackingSince = now
        if FileManager.default.fileExists(atPath: file.path) {
            do {
                let size = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize
                guard let size, size <= Self.maximumBytes else { throw CocoaError(.fileReadCorruptFile) }
                let value = try JSONDecoder().decode(Ledger.self, from: Data(contentsOf: file))
                let finished = value.completions ?? []
                guard value.version == nil || value.version == 1 || value.version == 2,
                      value.version != 2 || value.completions != nil,
                      Self.valid(value.trackingSince),
                      value.sessions.count <= Self.maximumRows, finished.count <= Self.maximumRows,
                      Set(value.sessions.map(\.id)).count == value.sessions.count,
                      Set(finished.map(\.id)).count == finished.count,
                      value.sessions.allSatisfy({ row in
                          row.seconds.isFinite && row.seconds > 0 && row.seconds <= Self.retention && row.endedAt >= row.startedAt &&
                          Self.valid(row.startedAt) && Self.valid(row.endedAt) &&
                          (-64_800...64_800).contains(row.recordedOffset ?? 0)
                      }),
                      finished.allSatisfy({ row in
                          Self.valid(row.completedAt) && (-64_800...64_800).contains(row.recordedOffset) &&
                          !row.bookID.isEmpty && !row.workKey.isEmpty
                      }) else { throw CocoaError(.fileReadCorruptFile) }
                trackingSince = value.trackingSince
                enabled = value.enabled
                sessions = value.sessions
                completions = finished
                // Migrate additively on the next atomic write. No reconstructed hours or finishes.
                dirty = value.version != 2
            } catch {
                unreadableLedger = true
                errorMessage = "Listening activity couldn’t be opened. Existing data was kept. Clear activity to start again."
            }
        }
        prune(now: now, timeZone: timeZone)
        frogRewards.reload(sessions: sessions, completions: completions, timeZone: timeZone)
    }

    private static func valid(_ date: Date) -> Bool { date >= .distantPast && date <= .distantFuture }

    func record(bookID: String, title: String, seconds: TimeInterval, endingAt now: Date,
                timeZone: TimeZone = .current, selectionID: UUID? = nil, author: String = "") {
        guard enabled, !unreadableLedger, !bookID.isEmpty, Self.valid(now),
              seconds.isFinite, seconds > 0, seconds <= 15 else { return }
        let measured = collectingSince.map { min(seconds, now.timeIntervalSince($0)) } ?? seconds
        let parts = ListeningLocalTime.slices(seconds: measured, endingAt: now, in: timeZone)
        guard let start = parts.first?.start else { return }
        collectingSince = nil
        prune(now: now, timeZone: timeZone)
        let sameSelection = active?.book == bookID && active?.selection == selectionID
        let knownAuthor = sameSelection && author.isEmpty ? (active?.author ?? "") : author
        if !sameSelection || active?.title != title || active?.author != knownAuthor {
            let work = CatalogRules().workKey(sourceID: "local", bookID: bookID, title: title, author: knownAuthor)
            active = (selectionID, bookID, title, knownAuthor, work)
        }
        guard let work = active?.work else { return }
        var sessionID: UUID?
        if sameSelection, let last = sessions.last, last.bookID == bookID,
           (-5...30).contains(start.timeIntervalSince(last.endedAt)), now >= last.endedAt {
            sessionID = last.sessionID
        }
        for part in parts {
            let duration = part.end.timeIntervalSince(part.start)
            frogRewards.listen(on: part.local.day, seconds: duration)
            // A short pause stays in the same listening session but starts another
            // measured run. Tolerate renderer jitter without writing one row per tick.
            if let index = sessions.indices.last, sessions[index].sessionID == sessionID,
               sessions[index].recordedOffset == part.local.offset,
               abs(part.start.timeIntervalSince(sessions[index].endedAt)) < 0.05,
               sessions[index].localTime(in: timeZone).nextHour == part.local.nextHour {
                sessions[index].endedAt = part.end
                sessions[index].seconds += duration
                sessions[index].title = title
                sessions[index].workKey = work
            } else {
                let id = UUID()
                sessions.append(.init(id: id, bookID: bookID, title: title, startedAt: part.start,
                                      endedAt: part.end, seconds: duration, recordedOffset: part.local.offset,
                                      continuationOf: sessionID, workKey: work))
                if sessionID == nil { sessionID = id }
            }
        }
        if sessions.count > Self.maximumRows {
            sessions.removeFirst(sessions.count - Self.maximumRows)
            frogRewards.reload(sessions: sessions, completions: completions, timeZone: timeZone)
        }
        dirty = true
    }

    func recordCompletion(bookID: String, at now: Date, timeZone: TimeZone = .current, selectionID: UUID? = nil) {
        guard enabled, !unreadableLedger, Self.valid(now),
              let active, active.book == bookID, active.selection == selectionID,
              let last = sessions.last, last.bookID == bookID else { return }
        completions.append(.init(id: last.sessionID, bookID: bookID, workKey: active.work, title: active.title,
                                 completedAt: now, recordedOffset: timeZone.secondsFromGMT(for: now)))
        frogRewards.finish(work: active.work)
        self.active = nil
        if completions.count > Self.maximumRows {
            completions.removeFirst(completions.count - Self.maximumRows)
            frogRewards.reload(sessions: sessions, completions: completions, timeZone: timeZone)
        }
        dirty = true
        flush()
    }

    func setEnabled(_ value: Bool, now: Date = Date()) {
        guard !unreadableLedger, enabled != value else { return }
        enabled = value
        active = nil
        collectingSince = value ? now : nil
        dirty = true
        flush()
    }

    func clear(now: Date = Date()) {
        sessions = []
        completions = []
        frogRewards.reload(sessions: [], completions: [], timeZone: .current)
        active = nil
        trackingSince = now
        collectingSince = now
        unreadableLedger = false
        errorMessage = nil
        dirty = true
        flush()
    }

    func prune(now: Date, timeZone: TimeZone = .current) {
        let today = ListeningDay(now, in: timeZone)
        guard lastPrunedDay != today else { return }
        lastPrunedDay = today
        let earliest = today.adding(months: -12).adding(days: 1)
        let count = sessions.count + completions.count
        sessions.removeAll { $0.localTime(in: timeZone).day < earliest }
        completions.removeAll { $0.day < earliest }
        if sessions.count + completions.count != count {
            frogRewards.reload(sessions: sessions, completions: completions, timeZone: timeZone)
            dirty = true
        }
    }

    func flush() {
        guard dirty, !unreadableLedger else { return }
        revision &+= 1
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            let data = try JSONEncoder().encode(Ledger(version: 2, trackingSince: trackingSince, enabled: enabled,
                                                       sessions: sessions, completions: completions))
            guard data.count <= Self.maximumBytes else { throw CocoaError(.fileWriteOutOfSpace) }
            try data.write(to: file, options: .atomic)
            dirty = false
            errorMessage = nil
        } catch { errorMessage = "Listening activity couldn’t be saved. Try again." }
    }

    func seconds(since date: Date) -> Double {
        sessions.reduce(0) { total, session in
            guard session.endedAt > date else { return total }
            if session.startedAt >= date { return total + session.seconds }
            // An older row may contain unrecorded gaps. Attribute its whole duration
            // at the start, just as the calendar does, instead of guessing a fraction.
            guard session.recordedOffset != nil else { return total }
            return total + min(session.seconds, session.endedAt.timeIntervalSince(date))
        }
    }
}
