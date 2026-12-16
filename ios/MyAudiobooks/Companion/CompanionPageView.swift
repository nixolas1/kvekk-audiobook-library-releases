import SwiftUI
import WebKit

struct CompanionPageView: UIViewRepresentable {
    let index: CompanionIndex
    let resources: CompanionResources
    let navigation: CompanionNavigation
    let open: (CompanionIndex.Illustration) -> Void
    let navigate: (Int, String?) -> Void
    let failed: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.defaultWebpagePreferences.allowsContentJavaScript = false
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        configuration.dataDetectorTypes = []
        configuration.setURLSchemeHandler(context.coordinator, forURLScheme: CompanionRenderContext.scheme)
        let webView = WKWebView(frame: .zero, configuration: configuration)
        webView.navigationDelegate = context.coordinator
        webView.allowsLinkPreview = false
        webView.scrollView.contentInsetAdjustmentBehavior = .never
        webView.accessibilityIdentifier = "companion-page"
        return webView
    }

    func updateUIView(_ webView: WKWebView, context: Context) {
        let coordinator = context.coordinator
        coordinator.owner = self
        guard let location = CompanionRenderContext.location(for: navigation, in: index),
              coordinator.requested != location else { return }
        coordinator.requested = location
        webView.load(URLRequest(url: location, cachePolicy: .reloadIgnoringLocalCacheData))
    }

    static func dismantleUIView(_ webView: WKWebView, coordinator: Coordinator) {
        webView.navigationDelegate = nil
        webView.stopLoading()
        coordinator.cancelAll()
    }

    @MainActor final class Coordinator: NSObject, WKNavigationDelegate, WKURLSchemeHandler {
        var owner: CompanionPageView
        var requested: URL?
        private var pending = [ObjectIdentifier: Task<Void, Never>]()

        init(_ owner: CompanionPageView) { self.owner = owner }

        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
            guard action.targetFrame?.isMainFrame == true, action.request.httpMethod == "GET",
                  let url = action.request.url else { return .cancel }
            switch CompanionRenderContext.route(url, in: owner.index) {
            case .page where action.navigationType == .other && url.path == requested?.path && url.query == requested?.query:
                return .allow
            case .open(let id) where action.navigationType == .linkActivated:
                owner.open(owner.index.images[id])
            case .link(let doc, let fragment) where action.navigationType == .linkActivated:
                if let chapter = owner.index.chapter(document: doc, fragment: fragment) { owner.navigate(chapter, fragment) }
            default: break
            }
            return .cancel
        }

        func webView(_ webView: WKWebView, start urlSchemeTask: any WKURLSchemeTask) {
            guard urlSchemeTask.request.httpMethod == "GET", let url = urlSchemeTask.request.url else {
                urlSchemeTask.didFailWithError(CompanionError.unsafe)
                return
            }
            let id = ObjectIdentifier(urlSchemeTask)
            let resources = owner.resources
            pending[id] = Task { [weak self] in
                do {
                    let result = try await resources.response(for: url)
                    guard let self, self.pending[id] != nil, !Task.isCancelled else { return }
                    let response = URLResponse(url: url, mimeType: result.mime, expectedContentLength: result.data.count,
                                               textEncodingName: result.mime == "text/html" ? "utf-8" : nil)
                    urlSchemeTask.didReceive(response)
                    guard self.pending[id] != nil else { return }
                    urlSchemeTask.didReceive(result.data)
                    guard self.pending.removeValue(forKey: id) != nil else { return }
                    urlSchemeTask.didFinish()
                } catch {
                    guard let self, self.pending.removeValue(forKey: id) != nil else { return }
                    urlSchemeTask.didFailWithError(error)
                }
            }
        }

        func webView(_ webView: WKWebView, stop urlSchemeTask: any WKURLSchemeTask) {
            pending.removeValue(forKey: ObjectIdentifier(urlSchemeTask))?.cancel()
        }

        func cancelAll() {
            for task in pending.values { task.cancel() }
            pending.removeAll()
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
            if (error as NSError).code != NSURLErrorCancelled { owner.failed() }
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
            if (error as NSError).code != NSURLErrorCancelled { owner.failed() }
        }

        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { owner.failed() }
    }
}
