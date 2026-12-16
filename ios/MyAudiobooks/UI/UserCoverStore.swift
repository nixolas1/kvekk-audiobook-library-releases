import Foundation
import ImageIO
import Observation
import SwiftUI
import UIKit

/// Installation-local overrides never replace source metadata or enter portable backups.
@MainActor @Observable final class UserCoverStore {
    private let root: URL
    private struct Entry: Codable {
        let filename: String
        let provider: String?
    }
    private var index: [String: Entry]
    private var generations: [String: UUID] = [:]
    private(set) var revision: UInt64 = 0
    private(set) var recoveryError: String?
    enum Failure: LocalizedError {
        case invalid, missing, superseded, recovery
        var errorDescription: String? { switch self { case .invalid: return "Choose a readable image smaller than 20 MB."; case .missing: return "This book is no longer in your library."; case .superseded: return "A newer cover selection replaced this one."; case .recovery: return "Saved cover choices need recovery. Existing cover files were preserved." } }
    }
    init(root: URL) {
        self.root = root.appending(path: "UserCovers", directoryHint: .isDirectory)
        let indexURL = self.root.appending(path: "index.json")
        if FileManager.default.fileExists(atPath: indexURL.path) {
            do {
                let data = try Data(contentsOf: indexURL)
                let decoder = JSONDecoder()
                if let legacy = try? decoder.decode([String: String].self, from: data) {
                    index = legacy.mapValues { Entry(filename: $0, provider: nil) }
                } else {
                    index = try decoder.decode([String: Entry].self, from: data)
                }
                recoveryError = nil
            }
            catch { index = [:]; recoveryError = "Saved cover choices could not be read. Cover files were preserved. Reopen the app after restoring access to its saved cover index." }
        } else { index = [:]; recoveryError = nil }
        // A missing/corrupt index is never evidence that the user's images are disposable.
        if recoveryError == nil && FileManager.default.fileExists(atPath: indexURL.path) {
            let retained = Set(index.values.map(\.filename))
            for file in (try? FileManager.default.contentsOfDirectory(at: self.root, includingPropertiesForKeys: nil)) ?? [] where Self.validFilename(file.lastPathComponent) && !retained.contains(file.lastPathComponent) {
                try? FileManager.default.removeItem(at: file)
            }
        }
    }
    func coverURL(bookID: String) -> URL? {
        _ = revision
        guard let filename = index[bookID]?.filename, Self.validFilename(filename) else { return nil }
        let url = root.appending(path: filename)
        guard FileManager.default.fileExists(atPath: url.path), url.resolvingSymlinksInPath().deletingLastPathComponent() == root.resolvingSymlinksInPath() else { return nil }
        return url
    }
    func provider(bookID: String) -> String? {
        coverURL(bookID: bookID) == nil ? nil : index[bookID]?.provider
    }
    func image(bookID: String) async -> UIImage? {
        guard let url = coverURL(bookID: bookID) else { return nil }
        return await Task.detached(priority: .userInitiated) { () -> UIImage? in
            guard let data = try? Data(contentsOf: url) else { return nil }
            return UIImage(data: data)
        }.value
    }
    private static func validFilename(_ value: String) -> Bool { value.hasPrefix("user-cover-") && value.hasSuffix(".jpg") && !value.contains("/") && !value.contains("\\") }
    func replace(data: Data, bookID: String, provider: String? = nil, stillExists: @escaping @MainActor () throws -> Bool) async throws {
        guard recoveryError == nil else { throw Failure.recovery }
        let generation = UUID(); generations[bookID] = generation
        let prepared = try await Task.detached(priority: .userInitiated) { () throws -> Data in
            guard !data.isEmpty, data.count <= 20 * 1024 * 1024,
                  let source = CGImageSourceCreateWithData(data as CFData, nil),
                  let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
                  let width = props[kCGImagePropertyPixelWidth] as? Int, let height = props[kCGImagePropertyPixelHeight] as? Int,
                  width > 0, height > 0, width <= 100_000, height <= 100_000, Int64(width) * Int64(height) <= 100_000_000,
                  let bitmap = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: 2048] as CFDictionary),
                  let jpeg = UIImage(cgImage: bitmap).jpegData(compressionQuality: 0.9) else { throw Failure.invalid }
            try Task.checkCancellation(); return jpeg
        }.value
        try Task.checkCancellation()
        guard generations[bookID] == generation else { throw Failure.superseded }
        guard try stillExists() else { throw Failure.missing }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let filename = "user-cover-\(UUID().uuidString).jpg", url = root.appending(path: "user-cover-\(UUID().uuidString).jpg")
        let finalURL = root.appending(path: filename)
        // No suspension between existence check, file/index commit and attachment.
        try prepared.write(to: url, options: .atomic)
        do { try FileManager.default.moveItem(at: url, to: finalURL) }
        catch { try? FileManager.default.removeItem(at: url); throw error }
        // Store attribution only, never a remote image URL, search query, or token.
        var next = index
        next[bookID] = Entry(filename: filename, provider: provider.map { String($0.prefix(120)) })
        do { try JSONEncoder().encode(next).write(to: root.appending(path: "index.json"), options: .atomic) }
        catch { try? FileManager.default.removeItem(at: finalURL); throw error }
        index = next; revision &+= 1
        // Retain old files for in-flight readers; local OS/app cleanup owns their lifetime.
    }
    func remove(bookID: String) throws {
        guard recoveryError == nil else { throw Failure.recovery }
        generations[bookID] = UUID()
        var next = index; next.removeValue(forKey: bookID)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try JSONEncoder().encode(next).write(to: root.appending(path: "index.json"), options: .atomic)
        index = next; revision &+= 1
    }
}
private struct UserCoverStoreKey: EnvironmentKey { static let defaultValue: UserCoverStore? = nil }
extension EnvironmentValues { var userCovers: UserCoverStore? { get { self[UserCoverStoreKey.self] } set { self[UserCoverStoreKey.self] = newValue } } }
