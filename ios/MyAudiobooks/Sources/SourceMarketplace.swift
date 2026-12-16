import Foundation
import CryptoKit
import Observation

struct SourceListing: Identifiable, Sendable {
    let id: String
    let name: String
    let summary: String
    let version: String
    let kind: String
    let tags: [String]
    let packageURL: URL
    let sha256: String
}
struct SourceInstallPreview: Identifiable, Sendable {
    let data: Data
    let package: SourcePackage
    let sha256: String
    let previousHosts: Set<String>
    let previousCapabilities: Set<String>
    var id: String { sha256 }
    var addedHosts: [String] { package.hosts.subtracting(previousHosts).sorted() }
    var addedCapabilities: [String] { Set(package.raw["capabilities"].strings).subtracting(previousCapabilities).sorted() }
}

actor SourceMarketplace {
    let transport: any SourceTransport
    init(transport: any SourceTransport = URLSessionSourceTransport()) { self.transport = transport }
    static func catalogURL(_ input: String) throws -> URL {
        guard let url = URL(string: input.trimmingCharacters(in: .whitespacesAndNewlines)), let host = url.host,
              SourceURLPolicy.validateHost(host) else { throw SourceError.invalid("Enter a public HTTPS catalog URL.") }
        _ = try SourceURLPolicy.validate(url, hosts: [host])
        if host == "github.com" {
            guard url.query == nil else { throw SourceError.invalid("Use a GitHub repository or catalog file without a query.") }
            let parts = url.path.split(separator: "/").map(String.init)
            guard parts.count >= 2 else { throw SourceError.invalid("Include the GitHub repository name.") }
            let repository = parts[1].hasSuffix(".git") ? String(parts[1].dropLast(4)) : parts[1]
            let suffix: String
            if parts.count == 2 { suffix = "main/marketplace.json" }
            else if parts.count >= 5 && parts[2] == "blob" { suffix = parts.dropFirst(3).joined(separator: "/") }
            else if parts.count >= 4 && parts[2] == "tree" { suffix = parts.dropFirst(3).joined(separator: "/") + "/marketplace.json" }
            else { throw SourceError.invalid("Use a GitHub repository, tree or catalog file URL.") }
            guard let selected = URL(string: "https://raw.githubusercontent.com/\(parts[0])/\(repository)/\(suffix)") else { throw SourceError.invalid("Invalid GitHub catalog URL.") }
            return try SourceURLPolicy.validate(selected, hosts: ["raw.githubusercontent.com"])
        }
        if url.query == nil && (url.path.hasSuffix("/") || host.hasSuffix(".github.io") && !url.lastPathComponent.contains(".")) {
            return url.appending(path: "marketplace.json")
        }
        return url
    }
    static func parse(_ data: Data, baseURL: URL) throws -> [SourceListing] {
        guard data.count <= 256 * 1024, let host = baseURL.host else { throw SourceError.invalid("The source catalog is too large.") }
        _ = try SourceURLPolicy.validate(baseURL, hosts: [host])
        let root = try JSONDecoder().decode(SourceJSON.self, from: data)
        guard root["catalogVersion"].text == "1", root["plugins"].array.count <= 200,
              case .array = root["plugins"] else { throw SourceError.invalid("Unsupported source catalog.") }
        var seen = Set<String>()
        return try root["plugins"].array.compactMap { row in
            if let id = row["id"].text, NativeSourceProviders.isHidden(id) { return nil }
            if let name = row["name"].text, NativeSourceProviders.isHiddenListing(name: name) { return nil }
            guard let id = row["id"].text, id.range(of: "^[a-z0-9][a-z0-9._-]{2,63}$", options: .regularExpression) != nil,
                  seen.insert(id).inserted, let name = row["name"].text, !sourceText(name).isEmpty,
                  let version = row["version"].text, version.range(of: "^[0-9A-Za-z][0-9A-Za-z.+-]{0,31}$", options: .regularExpression) != nil,
                  let reference = row["package"].text, !reference.isEmpty,
                  let url = URL(string: reference, relativeTo: baseURL)?.absoluteURL,
                  let hash = row["sha256"].text?.lowercased(), hash.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil else { throw SourceError.invalid("Invalid or duplicate source catalog entry.") }
            _ = try SourceURLPolicy.validate(url, hosts: [host])
            return SourceListing(id: id, name: sourceText(name, limit: 80), summary: sourceText(row["description"].text ?? "", limit: 1000), version: version,
                kind: sourceText(row["kind"].text ?? "", limit: 60), tags: Array(row["tags"].strings.prefix(12)).map { sourceText($0, limit: 40) }, packageURL: url, sha256: hash)
        }
    }
    func catalog(_ input: String) async throws -> [SourceListing] {
        let url = try Self.catalogURL(input)
        return try Self.parse(await transport.fetch(url, hosts: [url.host!]), baseURL: url)
    }
    func package(_ listing: SourceListing) async throws -> Data {
        guard !NativeSourceProviders.isHidden(listing.id) else { throw SourceError.invalid("This source is unavailable.") }
        let data = try await transport.fetch(listing.packageURL, hosts: [listing.packageURL.host!])
        try Self.verify(data, listing: listing)
        return data
    }
    nonisolated static func verify(_ data: Data, listing: SourceListing) throws {
        guard data.count <= 64 * 1024, hash(data) == listing.sha256 else { throw SourceError.invalid("Package checksum changed. Refresh the catalog before installing.") }
        let raw = try JSONDecoder().decode(SourceJSON.self, from: data)
        guard raw["id"].text == listing.id, raw["version"].text == listing.version else { throw SourceError.invalid("The package does not match its catalog listing.") }
    }
    nonisolated static func hash(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }
}

@MainActor @Observable final class SourceRegistry {
    static let changed = Notification.Name("MyAudiobooks.SourceRegistry.changed")
    private let defaults: UserDefaults
    nonisolated static let retiredSourceIDs: Set<String> = ["com.audiobookguild.store"]
    private let includesBuiltIns: Bool
    private let bundled: [String: Data]
    private var installed: [String: Data]
    private var removed: Set<String>
    private(set) var packages: [SourcePackage] = []
    private(set) var errors: [String] = []
    private(set) var isLoading = false
    @ObservationIgnored private var startupTask: Task<Void, Never>?
    var initialSourceIDs: Set<String> { Set(packages.map(\.id)).union(installed.keys.filter { !removed.contains($0) && !NativeSourceProviders.isHidden($0) }) }
    func ready() async { await startupTask?.value }
    init(bundle: Bundle = .main, defaults: UserDefaults = .standard, packages: [SourcePackage]? = nil) {
        self.defaults = defaults
        self.includesBuiltIns = packages == nil
        var bytes: [String: Data] = [:]
        for name in ["librivox-archive", "openlibrary-metadata", "deichman-libby", "goodreads", "audiobookbay"] {
            if let url = bundle.url(forResource: name + ".source", withExtension: "json"), let data = try? Data(contentsOf: url), let package = try? Self.parse(data) { bytes[package.id] = data }
        }
        self.bundled = packages == nil ? bytes : [:]
        self.installed = defaults.dictionary(forKey: "sources.installed.v1") as? [String: Data] ?? [:]
        self.removed = Set(defaults.stringArray(forKey: "sources.removed.v1") ?? []).union(Self.retiredSourceIDs)
        // Old releases accepted native IDs as community packages. Remove those
        // declarations so genuine native catalogs are restored without touching books.
        let activeNativeIDs = SourcePackage.reservedNativeIDs.subtracting(NativeSourceProviders.hiddenIDs)
        let obsolete = Self.retiredSourceIDs.union(activeNativeIDs).intersection(installed.keys)
        self.removed.subtract(activeNativeIDs)
        if !obsolete.isEmpty {
            for id in obsolete { installed[id] = nil }
            defaults.set(installed, forKey: "sources.installed.v1")
            defaults.set(Array(removed), forKey: "sources.removed.v1")
        }
        if let packages { self.packages = packages.filter { !Self.retiredSourceIDs.contains($0.id) && !NativeSourceProviders.isHidden($0.id) } }
        else { rebuild(); loadInstalled() }
    }
    nonisolated static func parse(_ data: Data) throws -> SourcePackage {
        guard data.count <= 64 * 1024 else { throw SourceError.tooLarge }
        guard let id = try JSONDecoder().decode(SourceJSON.self, from: data)["id"].text else { throw SourceError.invalid("This source has no identifier.") }
        guard !Self.retiredSourceIDs.contains(id) else { throw SourceError.invalid("This source is no longer available. Saved books and audio are kept.") }
        guard !SourcePackage.reservedNativeIDs.contains(id) else { throw SourceError.invalid("This catalog is built in and cannot be replaced by an add-on.") }
        return try SourcePackage(data: data, metadataOnly: id == "org.openlibrary.metadata" || id == "goodreads")
    }
    func preview(_ data: Data, parsedPackage: SourcePackage? = nil) throws -> SourceInstallPreview {
        guard !isLoading else { throw SourceError.invalid("Sources are still loading. Try again shortly.") }
        let package = try parsedPackage ?? Self.parse(data)
        guard package.declarationHash == SourceMarketplace.hash(data) else { throw SourceError.invalid("The source preview changed. Review it again.") }
        guard !package.isNativeDeclaration, !SourcePackage.reservedNativeIDs.contains(package.id) else { throw SourceError.invalid("This catalog is built in and cannot be replaced by an add-on.") }
        let previous = packages.first { $0.id == package.id }
        return SourceInstallPreview(data: data, package: package, sha256: SourceMarketplace.hash(data), previousHosts: previous?.hosts ?? [], previousCapabilities: Set(previous?.raw["capabilities"].strings ?? []))
    }
    func validateInstall(_ preview: SourceInstallPreview) throws -> SourcePackage {
        // Prior account/permission state must be known before accepting a replacement.
        guard !isLoading else { throw SourceError.invalid("Sources are still loading. Review this source again shortly.") }
        guard SourceMarketplace.hash(preview.data) == preview.sha256, installed.count < 50 || installed[preview.package.id] != nil else { throw SourceError.invalid("Too many installed sources, or preview bytes changed.") }
        let package = preview.package
        guard package.declarationHash == preview.sha256, !package.isNativeDeclaration,
              !SourcePackage.reservedNativeIDs.contains(package.id), !Self.retiredSourceIDs.contains(package.id) else { throw SourceError.invalid("The source preview changed. Review it again.") }
        return package
    }
    func install(_ preview: SourceInstallPreview) throws {
        let package = try validateInstall(preview)
        installed[package.id] = preview.data; removed.remove(package.id); persist()
        packages.removeAll { $0.id == package.id }; packages.append(package); sortPackages()
        NotificationCenter.default.post(name: Self.changed, object: self)
    }
    func remove(_ id: String) { guard !SourcePackage.reservedNativeIDs.contains(id) else { return }; installed[id] = nil; removed.insert(id); persist(); packages.removeAll { $0.id == id }; NotificationCenter.default.post(name: Self.changed, object: self) }
    private func persist() {
        defaults.set(installed, forKey: "sources.installed.v1"); defaults.set(Array(removed), forKey: "sources.removed.v1")
        NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
    }
    private func sortPackages() {
        packages.sort {
            if $0.isNativeDeclaration != $1.isNativeDeclaration { return !$0.isNativeDeclaration }
            return $0.id < $1.id
        }
    }
    private func loadInstalled() {
        let ids = installed.keys.filter { !NativeSourceProviders.isHidden($0) }.sorted()
        guard !ids.isEmpty else { return }
        var startupBytes: [String: Data] = [:]
        for id in ids.prefix(50) { startupBytes[id] = installed[id] }
        let snapshot = startupBytes
        isLoading = true
        startupTask = Task { [weak self] in
            do {
                let parsed = try await SourceParsing.run { () throws -> ([SourcePackage], [String]) in
                    var loaded: [SourcePackage] = [], errors: [String] = []
                    for id in snapshot.keys.sorted() {
                        try Task.checkCancellation()
                        do {
                            let package = try Self.parse(snapshot[id]!)
                            guard package.id == id else { throw SourceError.invalid("Saved source identity changed.") }
                            loaded.append(package)
                        } catch is CancellationError { throw CancellationError() }
                        catch { errors.append("\(id): \(error.localizedDescription)") }
                    }
                    return (loaded, errors)
                }
                guard let self, !Task.isCancelled else { return }
                for package in parsed.0 where self.installed[package.id] == snapshot[package.id] && !self.removed.contains(package.id) {
                    self.packages.removeAll { $0.id == package.id }
                    self.packages.append(package)
                }
                self.errors += parsed.1
                if ids.count > 50 { self.errors.append("Only the first 50 saved sources could be loaded.") }
                self.sortPackages()
                self.isLoading = false; self.startupTask = nil
                NotificationCenter.default.post(name: Self.changed, object: self)
            } catch {
                guard let self else { return }
                self.errors.append(error.localizedDescription)
                self.isLoading = false; self.startupTask = nil
                NotificationCenter.default.post(name: Self.changed, object: self)
            }
        }
    }
    private func rebuild() {
        // Bundled bytes are app-owned declarations. Cached community bytes are
        // decoded separately by loadInstalled, never on the main actor.
        let bytes = bundled
        var loaded: [SourcePackage] = []; var failures: [String] = []
        for id in bytes.keys.sorted() where !removed.contains(id) {
            do { loaded.append(try Self.parse(bytes[id]!)) } catch { failures.append("\(id): \(error.localizedDescription)") }
        }
        if includesBuiltIns {
            do { loaded.append(try AudibleCatalog.package()) } catch { failures.append("Audible: \(error.localizedDescription)") }
            do { loaded.append(try LibriVoxCatalog.package()) } catch { failures.append("LibriVox: \(error.localizedDescription)") }
        }
        packages = loaded; errors = failures
    }
}
