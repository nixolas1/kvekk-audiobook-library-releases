import Foundation
import SwiftData

struct AudioTrack: Codable, Equatable, Sendable {
    var filename: String
    var title: String
    var duration: Double
    var originalFilename: String? = nil
    var sizeBytes: Int64 = 0
    var portableData: Data? = nil

    enum CodingKeys: String, CodingKey { case filename, title, duration, originalFilename, sizeBytes, portableData }
    init(filename: String, title: String, duration: Double, originalFilename: String? = nil, sizeBytes: Int64 = 0, portableData: Data? = nil) {
        self.filename = filename; self.title = title; self.duration = duration
        self.originalFilename = originalFilename; self.sizeBytes = sizeBytes; self.portableData = portableData
    }
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        filename = try values.decode(String.self, forKey: .filename)
        title = try values.decode(String.self, forKey: .title)
        duration = try values.decode(Double.self, forKey: .duration)
        originalFilename = try values.decodeIfPresent(String.self, forKey: .originalFilename)
        sizeBytes = try values.decodeIfPresent(Int64.self, forKey: .sizeBytes) ?? 0
        portableData = try values.decodeIfPresent(Data.self, forKey: .portableData)
    }
}

// Frozen deployed schema: do not add fields here. New fields belong to LibrarySchema.
enum LibrarySchemaV1: VersionedSchema {
    static let versionIdentifier = Schema.Version(1, 0, 0)
    static var models: [any PersistentModel.Type] { [LibraryBook.self] }
    @Model final class LibraryBook {
        @Attribute(.unique) var id: String
        var title: String
        var author: String
        var tracksData: Data
        var trackIndex: Int
        var positionSeconds: Double
        var addedAt: Date
        var lastPlayedAt: Date?
        var finished: Bool

        init(id: String = UUID().uuidString, title: String, author: String = "Unknown author", tracks: [AudioTrack] = []) {
            self.id = id
            self.title = title
            self.author = author
            self.tracksData = (try? JSONEncoder().encode(tracks)) ?? Data()
            self.trackIndex = 0
            self.positionSeconds = 0
            self.addedAt = Date()
            self.finished = false
        }
        var tracks: [AudioTrack] {
            get { (try? JSONDecoder().decode([AudioTrack].self, from: tracksData)) ?? [] }
            set { tracksData = (try? JSONEncoder().encode(newValue)) ?? Data() }
        }
        var durationSeconds: Double { tracks.reduce(0) { $0 + $1.duration } }
    }
}

enum LibrarySchema: VersionedSchema {
    static let versionIdentifier = Schema.Version(2, 0, 0)
    static var models: [any PersistentModel.Type] { [LibraryBook.self, LibraryState.self] }
    @Model final class LibraryBook {
        @Attribute(.unique) var id: String
        var title: String
        var author: String
        var tracksData: Data
        var trackIndex: Int
        var positionSeconds: Double
        var addedAt: Date
        var lastPlayedAt: Date?
        var finished: Bool
        var portableData: Data = Data()
        var audioDirectory: String? = nil

        init(id: String = UUID().uuidString, title: String, author: String = "Unknown author", tracks: [AudioTrack] = []) {
            self.id = id
            self.title = title
            self.author = author
            self.tracksData = (try? JSONEncoder().encode(tracks)) ?? Data()
            self.trackIndex = 0
            self.positionSeconds = 0
            self.addedAt = Date()
            self.finished = false
        }
        var tracks: [AudioTrack] {
            get { (try? JSONDecoder().decode([AudioTrack].self, from: tracksData)) ?? [] }
            set { tracksData = (try? JSONEncoder().encode(newValue)) ?? Data() }
        }
        var durationSeconds: Double {
            let measured = tracks.reduce(0) { $0 + $1.duration }
            return measured > 0 ? measured : recordingDurationSeconds
        }
    }
}

typealias LibraryBook = LibrarySchema.LibraryBook

@Model final class LibraryState {
    @Attribute(.unique) var id: String = "portable"
    var payload: Data = Data()
    init(payload: Data = Data()) { self.payload = payload }
}

enum LibraryMigrationPlan: SchemaMigrationPlan {
    static var schemas: [any VersionedSchema.Type] { [LibrarySchemaV1.self, LibrarySchema.self] }
    static var stages: [MigrationStage] { [.lightweight(fromVersion: LibrarySchemaV1.self, toVersion: LibrarySchema.self)] }
}
