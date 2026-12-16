import Foundation
import Observation
import WebKit

extension DownpourVisiblePage {
    // The contentWorld: overloads return WebKit's actual value. The in:in:
    // overloads without a completion handler only schedule evaluation.
    @MainActor static func readSnapshot(in view: WKWebView) async throws -> String? {
        let value = try await view.evaluateJavaScript("window.downpourSnapshot?.()", in: nil, contentWorld: .defaultClient)
        return value as? String
    }

    @MainActor static func takeGesture(in view: WKWebView, destination: URL) async throws -> String? {
        let value = try await view.callAsyncJavaScript("return window.takeDownpourGesture?.(destination);",
            arguments: ["destination": destination.absoluteString], in: nil, contentWorld: .defaultClient)
        return value as? String
    }
}

/// Ordinary browser and bounded, read-only checks share just the app-scoped,
/// nonpersistent WebKit data store. They never inspect cookies or request bodies.
@MainActor @Observable final class DownpourWebPage: NSObject, WKNavigationDelegate, Identifiable {
    let webView: WKWebView
    private let automatic: Bool
    private let book: SourceBook?
    private var stopped = false
    private var failed = false
    private var navigation = UUID()
    @ObservationIgnored private var handoff: Task<Void, Never>?
    @ObservationIgnored var onDownload: ((DownpourEntry, URL) async throws -> Void)?
    @ObservationIgnored var onNavigate: (() -> Void)?
    private(set) var message: String?
    private(set) var preparing = false
    private(set) var queued = false

    init(dataStore: WKWebsiteDataStore, book: SourceBook?, automatic: Bool) {
        self.automatic = automatic
        self.book = book
        let config = WKWebViewConfiguration()
        config.websiteDataStore = dataStore
        config.mediaTypesRequiringUserActionForPlayback = .all
        config.userContentController.addUserScript(WKUserScript(source: DownpourVisiblePage.script,
            injectionTime: .atDocumentStart, forMainFrameOnly: true, in: .defaultClient))
        webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 750), configuration: config)
        super.init()
        webView.navigationDelegate = self
        webView.allowsBackForwardNavigationGestures = !automatic
    }

    func open(_ url: URL) {
        guard !stopped, !preparing, allows(url) else { return }
        message = nil
        failed = false
        webView.load(URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15))
    }

    func stop() {
        stopped = true
        handoff?.cancel()
        webView.stopLoading()
        webView.navigationDelegate = nil
        onDownload = nil
        onNavigate = nil
    }

    private func allows(_ url: URL) -> Bool {
        guard (try? SourceURLPolicy.validate(url, hosts: automatic ? DownpourCatalog.storefront : DownpourDelivery.hosts)) != nil else { return false }
        if automatic {
            if DownpourSnapshot.isLibrary(url) { return url.query == nil }
            return book.map { DownpourCatalog.handle(url) == $0.bookID } ?? false
        }
        return !url.pathComponents.contains { ["cart", "checkout", "checkouts"].contains($0.lowercased()) }
    }

    private func snapshot() async -> (URL, DownpourSnapshot)? {
        guard !stopped, !webView.isLoading, let url = webView.url, allows(url) else { return nil }
        let nonce = navigation
        guard let raw = try? await DownpourVisiblePage.readSnapshot(in: webView),
              !stopped, navigation == nonce, url == webView.url, raw.utf8.count <= 1024 * 1024,
              let page = try? JSONDecoder().decode(DownpourSnapshot.self, from: Data(raw.utf8)) else { return nil }
        return (url, page)
    }

    func readShelf() async throws -> DownpourShelf {
        open(DownpourCatalog.library)
        var reader = DownpourShelfReader()
        for _ in 0..<30 {
            try await Task.sleep(for: .milliseconds(500))
            if failed || stopped { break }
            guard let (url, page) = await snapshot() else { continue }
            let shelf = reader.observe(page, at: url, now: Date())
            if shelf != .unverified { return shelf }
        }
        return .unverified
    }

    func readPlayer(for book: SourceBook, shelf: DownpourShelf) async throws -> Bool {
        guard case .loaded = shelf, shelf.access(for: book) == .unverified,
              let product = DownpourCatalog.product(book.bookID) else { return false }
        open(product)
        for _ in 0..<12 {
            try await Task.sleep(for: .milliseconds(500))
            if failed || stopped { break }
            if let (url, page) = await snapshot(), page.confirmsPlay(at: url, for: book, shelf: shelf) { return true }
        }
        return false
    }

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        self.navigation = UUID()
        message = nil
        onNavigate?()
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        if (error as NSError).code != NSURLErrorCancelled { fail() }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        if (error as NSError).code != NSURLErrorCancelled { fail() }
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        navigation = UUID()
        onNavigate?()
        fail()
    }

    private func fail() {
        failed = true
        message = "Downpour couldn’t load. Try the library again or open it in Safari."
    }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
        guard !stopped, let url = action.request.url else { return .cancel }
        let main = action.targetFrame?.isMainFrame ?? true
        if !automatic, main, action.sourceFrame.isMainFrame, action.request.httpMethod == "GET",
           let page = webView.url, DownpourSnapshot.isLibrary(page), !preparing {
            let nonce = navigation
            let raw = try? await DownpourVisiblePage.takeGesture(in: webView, destination: url)
            guard !stopped, navigation == nonce, webView.url == page else { return .cancel }
            if let raw {
                guard let book, let onDownload, raw.utf8.count <= 16_384,
                      let entry = try? JSONDecoder().decode(DownpourEntry.self, from: Data(raw.utf8)),
                      entry.access(for: book) == .downloadable else {
                    message = "Open the matching audiobook in Kvekk, then tap its full Download button in your Downpour library."
                    return .cancel
                }
                guard (try? DownpourDelivery.validate(url)) != nil else {
                    message = DownpourDelivery.recovery
                    return .cancel
                }
                message = nil
                preparing = true
                handoff = Task { [weak self] in
                    defer { self?.preparing = false }
                    do {
                        try await onDownload(entry, url)
                        self?.queued = true
                    } catch is CancellationError { }
                    catch let error as DownloadFailure { self?.message = error.localizedDescription }
                    catch { self?.message = DownpourDelivery.reverify }
                }
                return .cancel
            }
        }
        guard allows(url), !action.shouldPerformDownload, !preparing else {
            if main && !automatic { message = "Use Safari for checkout or file delivery outside Downpour. Return here to check your library." }
            if automatic && main { failed = true }
            return .cancel
        }
        if action.targetFrame == nil {
            if !automatic { open(url) }
            return .cancel
        }
        return .allow
    }

    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse) async -> WKNavigationResponsePolicy {
        guard !stopped, let url = response.response.url, allows(url) else { return .cancel }
        guard response.canShowMIMEType, response.response.mimeType?.hasPrefix("audio/") != true,
              (response.response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Disposition")?.lowercased().contains("attachment") != true else {
            if !automatic { message = DownpourDelivery.recovery }
            return .cancel
        }
        return .allow
    }
}
