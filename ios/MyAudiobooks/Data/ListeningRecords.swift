import Foundation

struct PlaybackLocation: Codable, Equatable, Sendable {
    var trackIndex: Int
    var positionSeconds: Double
    var chapterTitle: String = ""
}
struct PlaybackHistoryEvent: Codable, Identifiable, Equatable, Sendable {
    var id: String = UUID().uuidString
    var bookID: String
    var kind: String
    var occurredAt: Date = Date()
    var location: PlaybackLocation
    var before: PlaybackLocation? = nil
    var remainingSeconds: Double? = nil
    // Existing journal entries have no captured zone and keep their local-display fallback.
    var recordedOffset: Int? = TimeZone.current.secondsFromGMT()

    func recordingZone(fallback: TimeZone) -> TimeZone {
        guard let recordedOffset, (-64_800...64_800).contains(recordedOffset) else { return fallback }
        return TimeZone(secondsFromGMT: recordedOffset) ?? fallback
    }
}
struct LibraryBookmark: Codable, Identifiable, Equatable, Sendable {
    var id: String = UUID().uuidString
    var bookID: String
    var title: String = "Bookmark"
    var trackIndex: Int
    var positionSeconds: Double
    var note: String = ""
    var createdAt: Date = Date()
}

extension LibraryBook {
    var portableFields: [String: JSONValue] {
        get { (try? JSONDecoder().decode([String: JSONValue].self, from: portableData)) ?? [:] }
        set { portableData = (try? JSONEncoder().encode(newValue)) ?? Data() }
    }
    private func text(_ key: String) -> String? { portableFields[key]?.string }
    private func setText(_ key: String, _ value: String?) {
        var fields = portableFields; fields[key] = value.map(JSONValue.string) ?? .null; portableFields = fields
    }
    var summary: String { get { text("description") ?? "" } set { setText("description", newValue) } }
    var coverURL: String? { get { text("coverUrl") } set { setText("coverUrl", newValue) } }
    var sourceID: String? { get { text("sourceId") } set { setText("sourceId", newValue) } }
    // Nonsecret recording provenance; absence never implies the account default market.
    var sourceMarketplace: String? { get { text("sourceMarketplace") } set { setText("sourceMarketplace", newValue) } }
    var sourceBookID: String? { get { text("sourceBookId") } set { setText("sourceBookId", newValue) } }
    var series: String? { get { text("series") } set { setText("series", newValue) } }
    var narrator: String? { get { text("narrator") } set { setText("narrator", newValue) } }
    var releaseDate: String? { get { text("releaseDate") } set { setText("releaseDate", newValue) } }
    var recordingDurationSeconds: Double {
        get { Double(portableFields.integer("durationMs")) / 1000 }
        set { var f = portableFields; f["durationMs"] = .integer(Int64((max(0, min(newValue.isFinite ? newValue : 0, 1e12)) * 1000).rounded())); portableFields = f }
    }
    var recordingSizeBytes: Int64 {
        get { portableFields.integer("sizeBytes") }
        set { var f = portableFields; f["sizeBytes"] = .integer(max(0, newValue)); portableFields = f }
    }
}

struct DownloadedAudioFile: Sendable {
    let url: URL
    let title: String
    let filename: String
}
