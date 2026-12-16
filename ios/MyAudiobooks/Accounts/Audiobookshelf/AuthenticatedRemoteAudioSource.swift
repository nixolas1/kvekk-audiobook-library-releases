import AVFoundation
import Foundation
import UniformTypeIdentifiers

/// The renderer sees an opaque asset only. Account credentials and server paths
/// stay within the provider's validated, revocable resource-loading session.
@MainActor final class AuthenticatedRemoteAudioSource {
    let asset: AVURLAsset
    let durationSeconds: Double
    let identity: String
    private let loader: AudiobookshelfResourceLoader
    init(identity: String, durationSeconds: Double, reference: URL, client: AudiobookshelfClient,
         isCurrent: @escaping @MainActor @Sendable () -> Bool) {
        self.identity = identity; self.durationSeconds = durationSeconds
        let url = URL(string: "kvekk-abs://audio/" + UUID().uuidString)!
        asset = AVURLAsset(url: url)
        loader = AudiobookshelfResourceLoader(reference: reference, client: client, isCurrent: isCurrent)
        asset.resourceLoader.setDelegate(loader, queue: .main)
    }
    var isValid: Bool { loader.valid && loader.isCurrent() }
    func invalidate() { loader.invalidate(); asset.cancelLoading() }
}
@MainActor private final class AudiobookshelfResourceLoader: NSObject, AVAssetResourceLoaderDelegate {
    let reference: URL
    let client: AudiobookshelfClient
    let isCurrent: @MainActor @Sendable () -> Bool
    var tasks: [ObjectIdentifier: Task<Void, Never>] = [:]
    var valid = true
    init(reference: URL, client: AudiobookshelfClient, isCurrent: @escaping @MainActor @Sendable () -> Bool) {
        self.reference = reference; self.client = client; self.isCurrent = isCurrent
    }
    func invalidate() { valid = false; for task in tasks.values { task.cancel() }; tasks.removeAll() }
    // AVFoundation invokes both synchronous callbacks on the delegate queue
    // installed above (.main). Register the task before acknowledging the request,
    // so a subsequent cancellation can always find it.
    nonisolated func resourceLoader(_ resourceLoader: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource loading: AVAssetResourceLoadingRequest) -> Bool {
        MainActor.assumeIsolated { begin(loading) }
    }
    private func begin(_ loading: AVAssetResourceLoadingRequest) -> Bool {
        guard valid, isCurrent() else { loading.finishLoading(with: AudiobookshelfError.staleAccount); return false }
        let key = ObjectIdentifier(loading)
        tasks[key] = Task { [weak self] in
            guard let self else { return }
            defer { self.tasks[key] = nil }
            do {
                let data = loading.dataRequest
                let offset = max(data?.requestedOffset ?? 0, data?.currentOffset ?? 0)
                let requested = data?.requestedLength ?? 1
                guard offset >= 0, requested >= 0 else { throw AudiobookshelfError.invalidResponse }
                // Stream bounded buffers through the full requested range. Finishing
                // after an arbitrary prefix would incorrectly signal end-of-file.
                let ceiling: Int64 = 16 * 1024 * 1024 * 1024
                let count = data?.requestsAllDataToEndOfResource == true ? ceiling : min(ceiling, Int64(max(1, requested)))
                guard offset <= Int64.max - count else { throw AudiobookshelfError.invalidResponse }
                var request = try await client.authenticatedRequest(reference)
                request.setValue("bytes=\(offset)-\(offset + count - 1)", forHTTPHeaderField: "Range")
                let config = URLSessionConfiguration.ephemeral; config.httpShouldSetCookies = false
                config.timeoutIntervalForRequest = 30; config.timeoutIntervalForResource = 604800
                let session = URLSession(configuration: config, delegate: AudiobookshelfRedirectGuard(client.policy), delegateQueue: nil)
                defer { session.invalidateAndCancel() }
                var opened = try await session.bytes(for: request)
                if (opened.1 as? HTTPURLResponse)?.statusCode == 401 {
                    _ = try await client.me(); request = try await client.authenticatedRequest(reference)
                    request.setValue("bytes=\(offset)-\(offset + count - 1)", forHTTPHeaderField: "Range")
                    opened = try await session.bytes(for: request)
                }
                guard valid, isCurrent(), let response = opened.1 as? HTTPURLResponse, response.statusCode == 206,
                      let range = response.value(forHTTPHeaderField: "Content-Range") else { throw AudiobookshelfError.invalidResponse }
                let components = range.replacingOccurrences(of: "bytes ", with: "").split(separator: "/")
                guard components.count == 2, let total = Int64(components[1]), total > offset,
                      components[0].split(separator: "-").first.flatMap({ Int64($0) }) == offset else { throw AudiobookshelfError.invalidResponse }
                if let info = loading.contentInformationRequest {
                    info.contentLength = total; info.isByteRangeAccessSupported = true
                    info.contentType = response.mimeType.flatMap { UTType(mimeType: $0)?.identifier } ?? UTType.audio.identifier
                }
                var chunk = Data(), received: Int64 = 0
                for try await byte in opened.0 {
                    received += 1; guard received <= count else { throw AudiobookshelfError.invalidResponse }
                    chunk.append(byte)
                    if chunk.count >= 65536 {
                        try Task.checkCancellation()
                        guard valid, isCurrent() else { throw AudiobookshelfError.staleAccount }
                        data?.respond(with: chunk); chunk.removeAll(keepingCapacity: true)
                    }
                }
                try Task.checkCancellation()
                guard valid, isCurrent() else { throw AudiobookshelfError.staleAccount }
                if !chunk.isEmpty { data?.respond(with: chunk) }
                loading.finishLoading()
            } catch is CancellationError { loading.finishLoading(with: CancellationError()) }
            catch { loading.finishLoading(with: error as? AudiobookshelfError ?? AudiobookshelfError.invalidResponse) }
        }
        return true
    }
    nonisolated func resourceLoader(_ resourceLoader: AVAssetResourceLoader, didCancel loadingRequest: AVAssetResourceLoadingRequest) {
        let key = ObjectIdentifier(loadingRequest)
        MainActor.assumeIsolated {
            if let task = tasks.removeValue(forKey: key) { task.cancel() }
        }
    }
}
extension AudiobookshelfService {
    func streamSource(bookID: String, trackIndex: Int) async throws -> AuthenticatedRemoteAudioSource {
        guard let client, let scope, let mapping = mapping(bookID: bookID),
              trackIndex >= 0 else { throw AudiobookshelfError.notConnected }
        let item = try await client.item(mapping.itemID)
        try requireCurrent(scope)
        guard self.mapping(bookID: bookID)?.id == mapping.id else { throw AudiobookshelfError.staleAccount }
        try adoptExpandedMedia(item, bookID: bookID)
        guard item.tracks.indices.contains(trackIndex) else { throw AudiobookshelfError.invalidResponse }
        let track = item.tracks[trackIndex], url = try client.policy.resolve(track.reference)
        let revision = item.mediaRevision
        return AuthenticatedRemoteAudioSource(identity: mapping.id.uuidString + ":" + revision + ":" + String(trackIndex),
            durationSeconds: track.duration, reference: url, client: client) { [weak self] in
                guard let self, self.scope == scope, let current = self.mapping(bookID: bookID) else { return false }
                return current.id == mapping.id && current.revision == revision
            }
    }
}
