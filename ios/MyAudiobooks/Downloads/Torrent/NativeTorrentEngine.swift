import Foundation
import NativeTorrent

enum NativeTorrentListenFailure: Int, Sendable { case none, permission, addressInUse, other }
struct NativeTorrentDiscoveryStatus: Sendable, Equatable {
    let peers: Int
    let dhtNodes: Int
    let trackerReplies: Int
    let trackerFailures: Int
    let listenFailures: Int
    let listenFailure: NativeTorrentListenFailure
    let dhtFailures: Int
    var userFacingSummary: String {
        func count(_ value: Int, _ singular: String, _ plural: String) -> String {
            "\(value) \(value == 1 ? singular : plural)"
        }
        var items = [
            count(peers, "peer", "peers"), count(dhtNodes, "discovery node", "discovery nodes"),
            count(trackerReplies, "tracker reply", "tracker replies"), count(trackerFailures, "tracker failure", "tracker failures")
        ]
        if listenFailures > 0 { items.append(count(listenFailures, "connection setup failure", "connection setup failures")) }
        if dhtFailures > 0 { items.append(count(dhtFailures, "discovery error", "discovery errors")) }
        return items.joined(separator: " · ")
    }
}
protocol NativeTorrentDiscoveryReporting: Sendable {
    func discoveryStatus() async -> NativeTorrentDiscoveryStatus?
}
struct NativeTorrentDiscoveryTimeout: LocalizedError, Sendable {
    let status: NativeTorrentDiscoveryStatus?
    let seconds: Int
    var errorDescription: String? {
        "The torrent file list did not arrive within \(seconds) seconds. " + (status.map { $0.userFacingSummary + ". " } ?? "") + "Try again, or choose another recording."
    }
}
enum NativeTorrentBridgeFailureReason: Sendable, Equatable { case network, operation }
struct NativeTorrentBridgeFailure: LocalizedError, Sendable {
    let code: Int32
    let reason: NativeTorrentBridgeFailureReason
    var errorDescription: String? {
        reason == .network ? "The torrent connection failed before its file list was received. Try again or choose another recording." : "The native torrent operation could not finish. Existing library audio was kept."
    }
}

/// Native calls run on one private background queue. Swift owns polling and copied values.
actor NativeTorrentEngine: NativeTorrentEngineProtocol, NativeTorrentDiscoveryReporting {
    private let worker: NativeTorrentWorker
    private var generation = UUID()
    private var busy = false
    private var lastDiscoveryStatus: NativeTorrentDiscoveryStatus?
    init(allowLocalFixture: Bool = false) {
        #if DEBUG
        worker = NativeTorrentWorker(allowLocalFixture: allowLocalFixture)
        #else
        worker = NativeTorrentWorker(allowLocalFixture: false)
        #endif
    }
    func fetchMetadata(magnet: String, directory: URL, timeoutSeconds: Int = 90) async throws -> NativeTorrentMetadata {
        guard !busy else { throw NativeTorrentError.failed }
        busy = true; lastDiscoveryStatus = nil; generation = UUID(); let token = generation
        do {
            let result = try await withTaskCancellationHandler {
                try await worker.startMetadata(magnet: magnet, directory: directory)
                let seconds = max(1, min(90, timeoutSeconds))
                let deadline = ContinuousClock.now.advanced(by: .seconds(seconds))
                var nextStatus = ContinuousClock.now
                while true {
                    try Task.checkCancellation()
                    guard generation == token else { throw NativeTorrentError.cancelled }
                    let result = try await worker.metadata()
                    guard generation == token else { throw NativeTorrentError.cancelled }
                    if ContinuousClock.now >= nextStatus {
                        lastDiscoveryStatus = try? await worker.discoveryStatus()
                        nextStatus = ContinuousClock.now.advanced(by: .seconds(1))
                    }
                    if let result {
                        lastDiscoveryStatus = (try? await worker.discoveryStatus()) ?? lastDiscoveryStatus
                        try await worker.pause()
                        guard generation == token else { throw NativeTorrentError.cancelled }
                        return result
                    }
                    guard ContinuousClock.now < deadline else { throw NativeTorrentDiscoveryTimeout(status: lastDiscoveryStatus, seconds: seconds) }
                    try await Task.sleep(for: .milliseconds(150))
                }
            } onCancel: { Task { await self.cancel() } }
            busy = false; return result
        } catch {
            try? await worker.pause(); busy = false
            if error is CancellationError { throw NativeTorrentError.cancelled }
            throw error
        }
    }
    func discoveryStatus() async -> NativeTorrentDiscoveryStatus? {
        if busy, let current = try? await worker.discoveryStatus() { lastDiscoveryStatus = current }
        return lastDiscoveryStatus
    }
    func download(metadata: NativeTorrentMetadata, magnet: String, infoHash: String, directory: URL, resumeURL: URL,
                  selected: Set<Int>, generation requestedGeneration: UUID,
                  onProgress: @escaping @Sendable (NativeTorrentProgress) -> Void) async throws -> [NativeTorrentFile] {
        guard !busy, !selected.isEmpty, selected.count <= 10_000 else { throw NativeTorrentError.invalidMetadata }
        busy = true; generation = requestedGeneration; let token = generation
        do {
            let files = try await withTaskCancellationHandler {
                try await worker.startDownload(metadata: metadata, magnet: magnet, infoHash: infoHash, directory: directory, resumeURL: resumeURL, selected: selected)
                while true {
                    try Task.checkCancellation()
                    guard generation == token else { throw NativeTorrentError.cancelled }
                    let progress = try await worker.progress()
                    guard generation == token else { throw NativeTorrentError.cancelled }
                    onProgress(progress)
                    if progress.verifiedComplete {
                        guard let result = try await worker.metadata(), result.infoHash == infoHash,
                              Set(result.files.map(\.index)) == selected else { throw NativeTorrentError.invalidMetadata }
                        try await worker.pause()
                        guard generation == token else { throw NativeTorrentError.cancelled }
                        return result.files
                    }
                    try await Task.sleep(for: .milliseconds(250))
                }
            } onCancel: { Task { await self.cancel() } }
            busy = false; return files
        } catch {
            try? await worker.pause(); busy = false
            if error is CancellationError { throw NativeTorrentError.cancelled }
            throw error
        }
    }
    func cancel() async {
        generation = UUID()
        try? await worker.pause() // Native pause joins disk/network work and saves resume before return.
    }
}

private struct NativeTorrentOpaqueHandle: @unchecked Sendable { let pointer: OpaquePointer }

private final class NativeTorrentWorker: @unchecked Sendable {
    private let queue = DispatchQueue(label: "app.mybooks.native-torrent", qos: .utility)
    private let allowLocalFixture: Bool
    private let offlineVerification: Bool
    private var handle: OpaquePointer?
    init(allowLocalFixture: Bool, offlineVerification: Bool = false) { self.allowLocalFixture = allowLocalFixture; self.offlineVerification = offlineVerification }
    deinit {
        if let handle { let value = NativeTorrentOpaqueHandle(pointer: handle); queue.async { mb_torrent_destroy(value.pointer) } }
    }
    private func perform<Value: Sendable>(_ operation: @escaping @Sendable (OpaquePointer) throws -> Value) async throws -> Value {
        try await withCheckedThrowingContinuation { continuation in
            queue.async { [self] in
                do {
                    if handle == nil {
                        var error = [CChar](repeating: 0, count: 256)
                        handle = offlineVerification ? mb_torrent_create_verifier(&error, error.count) : mb_torrent_create(allowLocalFixture ? 1 : 0, &error, error.count)
                    }
                    guard let handle else { throw NativeTorrentError.unavailable }
                    continuation.resume(returning: try operation(handle))
                } catch { continuation.resume(throwing: error) }
            }
        }
    }
    private static func check(_ status: Int32, message: [CChar]) throws {
        guard status < 0 else { return }
        switch status {
        case -2: throw NativeTorrentError.invalidMagnet
        case -3: throw NativeTorrentError.invalidMetadata
        case -4: throw NativeTorrentError.unsafePath
        case -5: throw NativeTorrentError.storage
        case -6: throw NativeTorrentError.cancelled
        default:
            let text = String(cString: message).lowercased()
            let network = ["metadata lookup", "tracker", "listen", "connection"].contains(where: text.contains)
            throw NativeTorrentBridgeFailure(code: status, reason: network ? .network : .operation)
        }
    }
    func startMetadata(magnet: String, directory: URL) async throws {
        try await perform { handle in
            var error = [CChar](repeating: 0, count: 256)
            let result = magnet.withCString { magnet in directory.path.withCString { path in
                mb_torrent_metadata_start(handle, magnet, path, &error, error.count)
            } }
            try Self.check(result, message: error)
        }
    }
    func discoveryStatus() async throws -> NativeTorrentDiscoveryStatus {
        try await perform { handle in
            var error = [CChar](repeating: 0, count: 256), value = MBTorrentDiscoveryStatus()
            let status = mb_torrent_metadata_status(handle, &value, &error, error.count)
            try Self.check(status, message: error)
            return NativeTorrentDiscoveryStatus(peers: max(0, Int(value.peers)), dhtNodes: max(0, Int(value.dht_nodes)),
                trackerReplies: max(0, Int(value.tracker_replies)), trackerFailures: max(0, Int(value.tracker_failures)),
                listenFailures: max(0, Int(value.listen_failures)), listenFailure: NativeTorrentListenFailure(rawValue: Int(value.listen_failure_kind)) ?? .other,
                dhtFailures: max(0, Int(value.dht_failures)))
        }
    }
    func metadata() async throws -> NativeTorrentMetadata? {
        try await perform { handle in
            var error = [CChar](repeating: 0, count: 256)
            var pointer: UnsafeMutablePointer<MBTorrentMetadata>?
            let status = mb_torrent_metadata_poll(handle, &pointer, &error, error.count)
            try Self.check(status, message: error)
            guard status == 1, let pointer else { return nil }
            defer { mb_torrent_metadata_free(pointer) }
            let value = pointer.pointee
            guard value.file_count <= 10_000, value.peer_count <= 128, value.torrent_size <= 8 * 1024 * 1024,
                  let namePointer = value.name, let hashPointer = value.info_hash,
                  let name = String(validatingUTF8: namePointer), let hash = String(validatingUTF8: hashPointer),
                  let raw = value.torrent_data, let entries = value.files else { throw NativeTorrentError.invalidMetadata }
            var files: [NativeTorrentFile] = []
            for index in 0..<Int(value.file_count) {
                let file = entries[index]
                guard let pointer = file.path, let path = String(validatingUTF8: pointer) else { throw NativeTorrentError.unsafePath }
                files.append(NativeTorrentFile(index: Int(file.index), path: path, bytes: file.bytes))
            }
            var hints: [String] = []
            if let pointers = value.peer_hints {
                for index in 0..<Int(value.peer_count) { if let pointer = pointers[index], let hint = String(validatingUTF8: pointer) { hints.append(hint) } }
            }
            return NativeTorrentMetadata(name: name, infoHash: hash, files: files,
                torrentData: Data(bytes: raw, count: Int(value.torrent_size)), peerHints: hints)
        }
    }
    func startDownload(metadata: NativeTorrentMetadata, magnet: String, infoHash: String, directory: URL, resumeURL: URL, selected: Set<Int>) async throws {
        try await perform { handle in
            guard selected.allSatisfy({ index in metadata.files.contains(where: { $0.index == index }) }) else { throw NativeTorrentError.invalidMetadata }
            let indices = selected.sorted().map(Int32.init)
            let hints = metadata.peerHints.prefix(128).map { strdup($0) }
            defer { hints.forEach { free($0) } }
            let immutableHints: [UnsafePointer<CChar>?] = hints.map { value in value.map { UnsafePointer<CChar>($0) } }
            var error = [CChar](repeating: 0, count: 256)
            let result = metadata.torrentData.withUnsafeBytes { raw in infoHash.withCString { hash in directory.path.withCString { path in resumeURL.path.withCString { resume in magnet.withCString { magnet in
                immutableHints.withUnsafeBufferPointer { hints in indices.withUnsafeBufferPointer { indices in
                    mb_torrent_download_start(handle, raw.bindMemory(to: UInt8.self).baseAddress, raw.count, hash, path, resume,
                        magnet, hints.baseAddress, hints.count, indices.baseAddress, indices.count, &error, error.count)
                } }
            } } } } }
            try Self.check(result, message: error)
        }
    }
    func progress() async throws -> NativeTorrentProgress {
        try await perform { handle in
            var error = [CChar](repeating: 0, count: 256), value = MBTorrentProgress()
            let result = mb_torrent_poll(handle, &value, &error, error.count)
            try Self.check(result, message: error)
            return NativeTorrentProgress(totalBytes: value.total_bytes, selectedBytes: value.selected_bytes,
                selectedCompletedBytes: value.selected_completed_bytes, downloadedBytes: value.downloaded_bytes,
                verifiedComplete: value.verified_complete != 0, checkingSavedPieces: value.checking_saved_pieces != 0,
                wantedDoneBytes: value.wanted_done_bytes, wantedTotalBytes: value.wanted_total_bytes)
        }
    }
    func pause() async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            queue.async { [self] in
                do {
                    if let handle {
                        var error = [CChar](repeating: 0, count: 256)
                        let status = mb_torrent_pause(handle, &error, error.count)
                        try Self.check(status, message: error)
                    }
                    continuation.resume()
                } catch { continuation.resume(throwing: error) }
            }
        }
    }
}

enum NativeTorrentSavedVerificationError: Error, LocalizedError {
    case timedOut
    var errorDescription: String? {
        "Checking saved pieces took too long. Your downloaded files were kept. Keep the app open and retry finishing the download."
    }
}

protocol NativeTorrentSavedVerifying: Sendable {
    func verify(metadata: NativeTorrentMetadata, magnet: String, directory: URL, resumeURL: URL, selected: Set<Int>) async throws
}
struct NativeTorrentSavedVerifier: NativeTorrentSavedVerifying {
    func verify(metadata: NativeTorrentMetadata, magnet: String, directory: URL, resumeURL: URL, selected: Set<Int>) async throws {
        let worker = NativeTorrentWorker(allowLocalFixture: false, offlineVerification: true)
        do {
            try await worker.startDownload(metadata: metadata, magnet: magnet, infoHash: metadata.infoHash, directory: directory, resumeURL: resumeURL, selected: selected)
            let deadline = ContinuousClock.now.advanced(by: .seconds(600))
            while ContinuousClock.now < deadline {
                try Task.checkCancellation()
                if try await worker.progress().verifiedComplete { try await worker.pause(); return }
                try await Task.sleep(for: .milliseconds(100))
            }
            throw NativeTorrentSavedVerificationError.timedOut
        } catch { try? await worker.pause(); throw error }
    }
}
