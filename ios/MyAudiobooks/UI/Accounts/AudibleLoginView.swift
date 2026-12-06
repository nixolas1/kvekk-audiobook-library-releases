import SwiftUI
import WebKit

struct AudibleLoginView: View {
    let attempt: AudibleLoginAttempt
    let onCancel: () -> Void
    let onReturn: (URL) -> Void
    @State private var failed = false
    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Text("Amazon sign-in · \(attempt.market.label)").font(.footnote).padding(8)
                if failed {
                    ContentUnavailableView("Sign-in page unavailable", systemImage: "wifi.exclamationmark",
                        description: Text("Cancel and try again. Your saved account has not changed."))
                } else {
                    AudibleLoginWebView(attempt: attempt, onReturn: onReturn, onFailure: { failed = true })
                }
            }.navigationTitle("Sign in to Audible").navigationBarTitleDisplayMode(.inline).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: onCancel) } }
        }.interactiveDismissDisabled()
    }
}
private struct AudibleLoginWebView: UIViewRepresentable {
    let attempt: AudibleLoginAttempt
    let onReturn: (URL) -> Void
    let onFailure: () -> Void
    func makeCoordinator() -> Coordinator { Coordinator(attempt: attempt, onReturn: onReturn, onFailure: onFailure) }
    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        let web = WKWebView(frame: .zero, configuration: config)
        web.navigationDelegate = context.coordinator
        web.load(URLRequest(url: attempt.url))
        return web
    }
    func updateUIView(_ view: WKWebView, context: Context) {}
    static func dismantleUIView(_ view: WKWebView, coordinator: Coordinator) { view.stopLoading(); view.navigationDelegate = nil }
    @MainActor final class Coordinator: NSObject, WKNavigationDelegate {
        let attempt: AudibleLoginAttempt
        let onReturn: (URL) -> Void
        let onFailure: () -> Void
        var consumed = false
        init(attempt: AudibleLoginAttempt, onReturn: @escaping (URL) -> Void, onFailure: @escaping () -> Void) {
            self.attempt = attempt; self.onReturn = onReturn; self.onFailure = onFailure
        }
        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = navigationAction.request.url, url.scheme == "https" else { decisionHandler(.cancel); return }
            if navigationAction.targetFrame?.isMainFrame == false { decisionHandler(.allow); return }
            guard url.host?.lowercased() == attempt.market.loginHost else { decisionHandler(.cancel); return }
            if url.path == "/ap/maplanding" {
                decisionHandler(.cancel)
                guard !consumed else { return }
                consumed = true
                onReturn(url) // Service checks encoded path, port, userinfo, unique code, attempt ID and expiry.
                return
            }
            decisionHandler(.allow)
        }
        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
            if (error as NSError).code != NSURLErrorCancelled { onFailure() }
        }
    }
}
