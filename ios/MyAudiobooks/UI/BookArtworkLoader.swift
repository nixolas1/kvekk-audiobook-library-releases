import Foundation
import UIKit
import ImageIO

struct BookArtworkImage: @unchecked Sendable { let image: UIImage }
protocol BookArtworkFetching: Sendable {
    func fetch(_ url: URL) async throws -> (Data, URLResponse)
}
private struct NativeBookArtworkFetching: BookArtworkFetching {
    func fetch(_ url: URL) async throws -> (Data, URLResponse) {
        let configuration = URLSessionConfiguration.default
        configuration.httpShouldSetCookies = false; configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        let session = URLSession(configuration: configuration, delegate: BookArtworkRedirects(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url); request.timeoutInterval = 15
        let (bytes, response) = try await session.bytes(for: request)
        guard response.expectedContentLength <= BookArtworkLoader.maximumBytes else { throw BookArtworkLoader.Failure.invalidImage }
        var data = Data()
        for try await byte in bytes {
            try Task.checkCancellation()
            guard data.count < BookArtworkLoader.maximumBytes else { throw BookArtworkLoader.Failure.invalidImage }
            data.append(byte)
        }
        return (data, response)
    }
}

/// One image policy and bounded cache for library, Now Playing, and system artwork.
/// Cache files are installation-local OS caches, never part of portable backups.
actor BookArtworkLoader {
    enum Failure: Error { case invalidImage }
    static let maximumBytes = 5 * 1024 * 1024
    static let shared = BookArtworkLoader()
    private let fetcher: any BookArtworkFetching
    private let cache: URLCache
    init(fetcher: (any BookArtworkFetching)? = nil, cache: URLCache? = nil) {
        self.fetcher = fetcher ?? NativeBookArtworkFetching()
        self.cache = cache ?? URLCache(memoryCapacity: 16 * 1024 * 1024, diskCapacity: 64 * 1024 * 1024, diskPath: "BookArtwork")
    }
    nonisolated static func address(_ raw: String?) -> URL? {
        guard let raw, var parts = URLComponents(string: raw) else { return nil }
        parts.fragment = nil
        guard let url = parts.url, (try? DownloadURLPolicy.publicHTTPS(url)) != nil else { return nil }
        return url
    }
    /// CarPlay must not start a network request while enumerating the library.
    func cachedImage(for url: URL) -> BookArtworkImage? {
        guard (try? DownloadURLPolicy.publicHTTPS(url)) != nil else { return nil }
        if let data = KoboCoverCache.shared.data(for: url), let image = Self.decode(data) { return image }
        let request = URLRequest(url: url)
        for candidate in [cache.cachedResponse(for: request), URLCache.shared.cachedResponse(for: request)].compactMap({ $0 }) {
            if let image = Self.decode(candidate.data) { return image }
        }
        return nil
    }
    func image(for url: URL) async throws -> BookArtworkImage {
        try DownloadURLPolicy.publicHTTPS(url)
        try Task.checkCancellation()
        if let image = cachedImage(for: url) { try Task.checkCancellation(); return image }
        let request = URLRequest(url: url)
        let (data, response) = try await fetcher.fetch(url)
        try Task.checkCancellation()
        guard let response = response as? HTTPURLResponse, (200..<300).contains(response.statusCode),
              let finalURL = response.url, (try? DownloadURLPolicy.publicHTTPS(finalURL)) != nil,
              let image = Self.decode(data) else { throw Failure.invalidImage }
        cache.storeCachedResponse(CachedURLResponse(response: response, data: data), for: request)
        return image
    }
    private static func decode(_ data: Data) -> BookArtworkImage? {
        guard !data.isEmpty, data.count <= maximumBytes,
              let source = CGImageSourceCreateWithData(data as CFData, nil),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int,
              let height = properties[kCGImagePropertyPixelHeight] as? Int,
              width > 0, height > 0, width <= 8192, height <= 8192, width * height <= 32_000_000,
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0,
                  [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: 2048] as CFDictionary) else { return nil }
        return BookArtworkImage(image: UIImage(cgImage: image))
    }
}
private final class BookArtworkRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private var count = 0
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        let count = lock.withLock { self.count += 1; return self.count }
        completionHandler(try? DownloadURLPolicy.redirected(request, count: count))
    }
}
