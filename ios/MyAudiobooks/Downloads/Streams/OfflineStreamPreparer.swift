import Foundation
import CryptoKit

private final class StreamHTTPSDelegate: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let hosts: Set<String>
    private let lock = NSLock()
    private var redirects: [Int: Int] = [:]
    init(hosts: Set<String>) { self.hosts = hosts }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        let count = lock.withLock { redirects[task.taskIdentifier, default: 0] += 1; return redirects[task.taskIdentifier]! }
        guard let url = request.url, (try? DownloadURLPolicy.initial(url, allowedHosts: hosts)) != nil,
              var clean = try? DownloadURLPolicy.redirected(request, count: count) else { completionHandler(nil); return }
        if let range = task.originalRequest?.value(forHTTPHeaderField: "Range") { clean.setValue(range, forHTTPHeaderField: "Range") }
        completionHandler(clean)
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) { lock.withLock { _ = redirects.removeValue(forKey: task.taskIdentifier) } }
}
private struct StreamSegmentReceipt: Codable {
    let identity: String
    let size: Int
    let sha256: String
}

protocol OfflineStreamPreparingService: Sendable {
    func prepare(acquisition: StreamAcquisition, allowedHosts: Set<String>, workspace: URL, unmeteredOnly: Bool,
                 cancelled: @escaping @Sendable () -> Bool, progress: @escaping @Sendable (Double) -> Void) async throws -> URL
}

actor OfflineStreamPreparing: OfflineStreamPreparingService {
    typealias Fetch = @Sendable (URL, StreamByteRange?, Int) async throws -> (Data, URL)
    private var busy = false
    private let injectedFetch: Fetch?
    init(fetch: Fetch? = nil) { injectedFetch = fetch }

    func prepare(acquisition: StreamAcquisition, allowedHosts: Set<String>, workspace: URL, unmeteredOnly: Bool = false,
                 cancelled: @escaping @Sendable () -> Bool = { false },
                 progress: @escaping @Sendable (Double) -> Void = { _ in }) async throws -> URL {
        // A paused generation must finish cancellation before another generation shares its receipt directory.
        while busy { try await Task.sleep(for: .milliseconds(50)) }
        try Task.checkCancellation()
        busy = true
        defer { busy = false }
        try DownloadURLPolicy.initial(acquisition.manifestURL, allowedHosts: allowedHosts)
        let root = workspace.standardizedFileURL
        guard root.isFileURL, root == root.resolvingSymlinksInPath() else { throw LibraryError.unsafePath }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        let delegate = StreamHTTPSDelegate(hosts: allowedHosts)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpCookieStorage = nil; configuration.httpShouldSetCookies = false
        configuration.urlCredentialStorage = nil; configuration.urlCache = nil
        configuration.allowsCellularAccess = !unmeteredOnly
        configuration.allowsExpensiveNetworkAccess = !unmeteredOnly
        configuration.timeoutIntervalForRequest = 30; configuration.timeoutIntervalForResource = 7 * 24 * 60 * 60
        let session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let fetch: Fetch = injectedFetch ?? { url, range, maximum in
            try await Self.fetch(url, range: range, maximum: maximum, session: session, hosts: allowedHosts)
        }
        func checkedFetch(_ url: URL, _ range: StreamByteRange?, _ maximum: Int) async throws -> (Data, URL) {
            try Task.checkCancellation()
            guard !cancelled() else { throw CancellationError() }
            try DownloadURLPolicy.initial(url, allowedHosts: allowedHosts)
            guard range == nil || range?.validatedEnd != nil else { throw StreamFailure.unsupported }
            let result = try await fetch(url, range, maximum)
            try DownloadURLPolicy.initial(result.1, allowedHosts: allowedHosts)
            guard result.0.count <= maximum else { throw StreamFailure.unsupported }
            return result
        }
        var locator = acquisition.manifestURL
        var parsed: StreamManifest?
        var visited: Set<URL> = []
        for _ in 0..<4 {
            guard visited.insert(locator).inserted else { throw StreamFailure.unsupported }
            let (data, finalURL) = try await checkedFetch(locator, nil, 2 * 1024 * 1024)
            let manifest = try acquisition.kind == .hls ? HLSManifest.parse(data, base: finalURL) : DASHManifest.parse(data, base: finalURL)
            if let child = manifest.childPlaylist { locator = child } else { parsed = manifest; break }
        }
        guard let manifest = parsed, !manifest.segments.isEmpty else { throw StreamFailure.unsupported }
        var payloads: [URL] = []
        var outputHandle: FileHandle?
        var currentPart = -1
        defer {
            try? outputHandle?.close()
            payloads.forEach { try? FileManager.default.removeItem(at: $0) }
        }
        var total: Int64 = 0
        var keys: [URL: Data] = [:] // Ephemeral only. AES keys never enter receipts or logs.
        let indexed = manifest.parts.enumerated().flatMap { part, value in value.segments.map { (part, $0) } }
        guard manifest.parts.count <= 1000, indexed.count <= StreamManifest.maximumSegments else { throw StreamFailure.unsupported }
        for (index, entry) in indexed.enumerated() {
            let (part, segment) = entry
            if part != currentPart {
                try outputHandle?.synchronize(); try outputHandle?.close()
                let payload = root.appending(path: String(format: "assembled-%04d.audio", part))
                if FileManager.default.fileExists(atPath: payload.path) { try FileManager.default.removeItem(at: payload) }
                guard FileManager.default.createFile(atPath: payload.path, contents: nil) else { throw StreamFailure.invalid("The stream workspace could not be written.") }
                payloads.append(payload); outputHandle = try FileHandle(forWritingTo: payload); currentPart = part
            }
            try Task.checkCancellation()
            guard !cancelled() else { throw CancellationError() }
            let identity = Self.hash(Data((segment.url.absoluteString + "|\(segment.range?.offset ?? -1)|\(segment.range?.length ?? -1)|\(segment.wholeFile)|" + (segment.encryption?.keyURL.absoluteString ?? "") + "|" + (segment.encryption?.iv.base64EncodedString() ?? "")).utf8))
            let name = String(format: "%05d", index)
            let segmentFile = root.appending(path: name + ".segment")
            let receiptFile = root.appending(path: name + ".json")
            if segment.wholeFile {
                guard segment.range == nil, segment.encryption == nil else { throw StreamFailure.unsupported }
                var reusable = false
                if let bytes = try? Data(contentsOf: receiptFile), bytes.count <= 4096,
                   let receipt = try? JSONDecoder().decode(StreamSegmentReceipt.self, from: bytes), receipt.identity == identity,
                   receipt.size > 0, receipt.size <= OfflineAudioBudget.maximum,
                   (try? segmentFile.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey]))?.isSymbolicLink == false,
                   (try? segmentFile.resourceValues(forKeys: [.fileSizeKey]))?.fileSize == receipt.size,
                   (try? Self.hashFile(segmentFile)) == receipt.sha256 { reusable = true }
                if !reusable {
                    let capacity = try root.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage ?? 0
                    guard capacity > OfflineAudioBudget.reserve else { throw StreamFailure.invalid("Free storage before downloading this recording.") }
                    let maximum = min(OfflineAudioBudget.maximum, capacity - OfflineAudioBudget.reserve)
                    let temporary = root.appending(path: UUID().uuidString + ".transfer")
                    defer { try? FileManager.default.removeItem(at: temporary) }
                    let receipt: StreamSegmentReceipt
                    if injectedFetch != nil {
                        let bytes = try await checkedFetch(segment.url, nil, Int(maximum)).0
                        try Task.checkCancellation()
                        try bytes.write(to: temporary, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                        receipt = StreamSegmentReceipt(identity: identity, size: bytes.count, sha256: Self.hash(bytes))
                    } else {
                        receipt = try await Self.fetchLargeFile(segment.url, destination: temporary, maximum: maximum,
                            session: session, hosts: allowedHosts, identity: identity, cancelled: cancelled)
                    }
                    try Task.checkCancellation()
                    if FileManager.default.fileExists(atPath: segmentFile.path) { try FileManager.default.removeItem(at: segmentFile) }
                    try FileManager.default.moveItem(at: temporary, to: segmentFile)
                    try JSONEncoder().encode(receipt).write(to: receiptFile, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                }
                let input = try FileHandle(forReadingFrom: segmentFile)
                defer { try? input.close() }
                while let bytes = try input.read(upToCount: 65536), !bytes.isEmpty {
                    try Task.checkCancellation()
                    guard !cancelled() else { throw CancellationError() }
                    guard total <= OfflineAudioBudget.maximum - Int64(bytes.count) else { throw StreamFailure.invalid("This offline recording exceeded the supported storage size.") }
                    total += Int64(bytes.count)
                    try outputHandle?.write(contentsOf: bytes)
                }
                progress(Double(index + 1) / Double(indexed.count) * 0.9)
                continue
            }
            var data: Data?
            if let receiptBytes = try? Data(contentsOf: receiptFile), receiptBytes.count <= 4096,
               let receipt = try? JSONDecoder().decode(StreamSegmentReceipt.self, from: receiptBytes),
               receipt.identity == identity, receipt.size > 0, receipt.size <= 64 * 1024 * 1024,
               (try? segmentFile.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey]))?.isSymbolicLink == false,
               let saved = try? Data(contentsOf: segmentFile), saved.count == receipt.size, Self.hash(saved) == receipt.sha256 { data = saved }
            if data == nil {
                let capacity = try root.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage ?? 0
                guard capacity > 256 * 1024 * 1024 else { throw StreamFailure.invalid("Free storage before downloading this recording.") }
                var downloaded = try await checkedFetch(segment.url, segment.range, 64 * 1024 * 1024).0
                guard !downloaded.isEmpty else { throw StreamFailure.unsupported }
                if let encryption = segment.encryption {
                    let key: Data
                    if let retained = keys[encryption.keyURL] { key = retained }
                    else { key = try await checkedFetch(encryption.keyURL, nil, 16).0; keys[encryption.keyURL] = key }
                    guard key.count == 16, encryption.iv.count == 16 else { throw StreamFailure.unsupported }
                    downloaded = try Self.decrypt(downloaded, key: key, iv: encryption.iv)
                }
                try Task.checkCancellation()
                guard !cancelled() else { throw CancellationError() }
                try downloaded.write(to: segmentFile, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                try JSONEncoder().encode(StreamSegmentReceipt(identity: identity, size: downloaded.count, sha256: Self.hash(downloaded))).write(to: receiptFile, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                data = downloaded
            }
            guard let data, total <= 16 * 1024 * 1024 * 1024 - Int64(data.count) else { throw StreamFailure.unsupported }
            total += Int64(data.count)
            try outputHandle?.write(contentsOf: data)
            progress(Double(index + 1) / Double(indexed.count) * 0.9)
        }
        try outputHandle?.synchronize(); try outputHandle?.close(); outputHandle = nil
        let capacity = try root.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage ?? 0
        guard let outputBudget = OfflineAudioBudget.outputCapacity(available: capacity, libraryCopy: true) else { throw StreamFailure.invalid("Free storage before saving this offline recording.") }
        let output = root.appending(path: UUID().uuidString + ".m4b")
        _ = try await OfflineAudioPreparer.prepareParts(inputs: payloads, output: output,
            maximumBytes: outputBudget, cancelled: cancelled)
        do {
            _ = try await DownloadAudioValidator.shared.validate(output, expectedBytes: nil)
            try Task.checkCancellation()
            guard !cancelled() else { throw CancellationError() }
        } catch { try? FileManager.default.removeItem(at: output); throw error }
        progress(1)
        return output
    }
    private static func hashFile(_ file: URL) throws -> String {
        let input = try FileHandle(forReadingFrom: file)
        defer { try? input.close() }
        var hash = SHA256()
        while let bytes = try input.read(upToCount: 65536), !bytes.isEmpty {
            try Task.checkCancellation(); hash.update(data: bytes)
        }
        return hash.finalize().map { String(format: "%02x", $0) }.joined()
    }
    private static func fetchLargeFile(_ url: URL, destination: URL, maximum: Int64, session: URLSession,
                                      hosts: Set<String>, identity: String, cancelled: @escaping @Sendable () -> Bool) async throws -> StreamSegmentReceipt {
        try DownloadURLPolicy.initial(url, allowedHosts: hosts)
        var request = URLRequest(url: url); request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        let (bytes, response) = try await session.bytes(for: request)
        guard let response = response as? HTTPURLResponse, response.statusCode == 200, let final = response.url,
              response.expectedContentLength <= maximum else { throw StreamFailure.invalid("This recording exceeded the available download storage.") }
        try DownloadURLPolicy.initial(final, allowedHosts: hosts)
        guard FileManager.default.createFile(atPath: destination.path, contents: nil) else { throw StreamFailure.unsupported }
        let output = try FileHandle(forWritingTo: destination)
        defer { try? output.close() }
        var hash = SHA256(), buffer = Data(), count: Int64 = 0
        for try await byte in bytes {
            guard count < maximum else { throw StreamFailure.invalid("This recording exceeded the available download storage.") }
            buffer.append(byte); count += 1
            if buffer.count == 65536 {
                try Task.checkCancellation(); guard !cancelled() else { throw CancellationError() }
                try output.write(contentsOf: buffer); hash.update(data: buffer); buffer.removeAll(keepingCapacity: true)
            }
        }
        try Task.checkCancellation(); guard !cancelled(), count > 0,
            response.expectedContentLength < 0 || count == response.expectedContentLength else { throw StreamFailure.invalid("This recording download was incomplete. Retry to continue.") }
        if !buffer.isEmpty { try output.write(contentsOf: buffer); hash.update(data: buffer) }
        try output.synchronize()
        return StreamSegmentReceipt(identity: identity, size: Int(count), sha256: hash.finalize().map { String(format: "%02x", $0) }.joined())
    }
    private static func hash(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }
    private static func decrypt(_ input: Data, key: Data, iv: Data) throws -> Data {
        var output = Data(count: input.count + 16), written = 0
        let capacity = output.count
        let result = input.withUnsafeBytes { source in key.withUnsafeBytes { key in iv.withUnsafeBytes { iv in output.withUnsafeMutableBytes { destination in
            MADecryptStreamSegment(source.bindMemory(to: UInt8.self).baseAddress, input.count, key.bindMemory(to: UInt8.self).baseAddress,
                iv.bindMemory(to: UInt8.self).baseAddress, destination.bindMemory(to: UInt8.self).baseAddress, capacity, &written)
        } } } }
        guard result == 0, written > 0, written <= capacity else { throw StreamFailure.unsupported }
        output.count = written
        return output
    }
    private static func fetch(_ url: URL, range: StreamByteRange?, maximum: Int, session: URLSession, hosts: Set<String>) async throws -> (Data, URL) {
        try DownloadURLPolicy.initial(url, allowedHosts: hosts)
        var request = URLRequest(url: url)
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        if let range {
            guard let end = range.validatedEnd else { throw StreamFailure.unsupported }
            request.setValue("bytes=\(range.offset)-\(end)", forHTTPHeaderField: "Range")
        }
        let (bytes, response) = try await session.bytes(for: request)
        guard let response = response as? HTTPURLResponse, let final = response.url,
              response.statusCode == (range == nil ? 200 : 206), response.expectedContentLength <= maximum else { throw StreamFailure.invalid("This stream could not be downloaded. Refresh its source and retry.") }
        try DownloadURLPolicy.initial(final, allowedHosts: hosts)
        if let range {
            guard let end = range.validatedEnd, let contentRange = response.value(forHTTPHeaderField: "Content-Range"), contentRange.hasPrefix("bytes \(range.offset)-\(end)/") else { throw StreamFailure.unsupported }
        }
        var data = Data()
        for try await byte in bytes {
            if data.count % 65536 == 0 { try Task.checkCancellation() }
            guard data.count < maximum else { throw StreamFailure.invalid("This stream segment is too large.") }
            data.append(byte)
        }
        guard range == nil || Int64(data.count) == range?.length else { throw StreamFailure.unsupported }
        return (data, final)
    }
}
