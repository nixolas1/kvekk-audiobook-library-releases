import SwiftUI
import WebKit

struct HTMLSourceAccountView: View {
    @Environment(\.listenerPalette) private var palette
    let package: SourcePackage
    @Environment(HTMLSourceAccountService.self) private var service
    @State private var login: HTMLLoginAttempt?
    @State private var message: String?
    @State private var confirmSignOut = false
    var body: some View {
        ListenerFlow {
            Section(package.name) {
                Text("Public search is available without signing in. Sign in only if the source requires an account for a recording.")
                Text(statusLabel)
                    .foregroundStyle(palette.onSurfaceVariant).accessibilityIdentifier("html-account-status")
                Button("Sign in on source website") {
                    do {
                        let config = try HTMLSourceAccountConfiguration(package: package)
                        login = HTMLLoginAttempt(id: try service.beginLogin(package: package), configuration: config)
                    } catch { message = error.localizedDescription }
                }.accessibilityIdentifier("html-source-sign-in")
                if [.saved, .signedIn].contains(service.status(sourceID: package.id)) {
                    Button("Check sign-in") { Task { do { try await service.revalidate(package: package) } catch { message = error.localizedDescription } } }
                    Button("Sign out", role: .destructive) { confirmSignOut = true }
                        .foregroundStyle(.red)
                }
            }
            Section {
                Text("Your password stays in the source’s website form. Only verified website session cookies are saved securely on this iPhone; they are excluded from backups. Signing out keeps your books and audio.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
        }.navigationTitle(package.name).navigationBarTitleDisplayMode(.inline)
            .task(id: package.id + package.version) {
                do { try await service.revalidate(package: package) }
                catch { message = error.localizedDescription }
            }
            .confirmationDialog("Sign out of " + package.name + "?", isPresented: $confirmSignOut, titleVisibility: .visible) {
                Button("Sign out", role: .destructive) { do { try service.logout(package: package) } catch { message = error.localizedDescription } }
                Button("Cancel", role: .cancel) {}
            } message: { Text("Your books and audio stay on this iPhone.") }
            .sheet(item: $login) { attempt in
                HTMLSourceLoginView(package: package, attempt: attempt, service: service)
            }
            .alert("Source sign-in", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
                Button("OK") { message = nil }
            } message: { Text(message ?? "") }
    }
    private var statusLabel: String {
        switch service.status(sourceID: package.id) {
        case .signedIn: "Signed in on this iPhone"
        case .saved: "Saved session; sign-in needs checking"
        case .checking: "Checking sign-in…"
        case .signedOut: "Not signed in"
        }
    }
}

private struct HTMLLoginAttempt: Identifiable {
    let id: UUID
    let configuration: HTMLSourceAccountConfiguration
}

private struct HTMLSourceLoginView: View {
    let package: SourcePackage
    let attempt: HTMLLoginAttempt
    let service: HTMLSourceAccountService
    @Environment(\.dismiss) private var dismiss
    @State private var webView = WKWebView(frame: .zero, configuration: {
        let config = WKWebViewConfiguration(); config.websiteDataStore = .nonPersistent(); return config
    }())
    @State private var verifying = false
    @State private var message: String?
    @State private var succeeded = false
    @State private var verificationTask: Task<Void, Never>?
    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Text("Sign in below, then tap Verify sign-in. Verification checks a separate account page.")
                    .font(.footnote).padding(12)
                if let message { Text(message).font(.footnote).foregroundStyle(.red).padding(.horizontal, 12) }
                HTMLLoginBrowser(webView: webView, configuration: attempt.configuration) { message = $0 }
            }.navigationTitle("Sign in to \(package.name)").navigationBarTitleDisplayMode(.inline).navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { cancel(); dismiss() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(verifying ? "Verifying…" : "Verify sign-in") { verify() }.disabled(verifying)
                    }
                }
                .onDisappear { if !succeeded { cancel() }; webView.stopLoading() }
        }
    }
    private func cancel() {
        verificationTask?.cancel()
        service.cancelLogin(sourceID: package.id, attempt: attempt.id)
    }
    private func verify() {
        verifying = true; message = nil
        verificationTask = Task { @MainActor in
            defer { verifying = false }
            let cookies = await withCheckedContinuation { continuation in
                webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { continuation.resume(returning: $0) }
            }
            do {
                try await service.verifyLogin(package: package, cookies: cookies, attempt: attempt.id)
                try Task.checkCancellation(); succeeded = true; dismiss()
            } catch is CancellationError { }
            catch { message = error.localizedDescription }
        }
    }
}

private struct HTMLLoginBrowser: UIViewRepresentable {
    let webView: WKWebView
    let configuration: HTMLSourceAccountConfiguration
    let onError: (String) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(hosts: configuration.hosts, onError: onError) }
    func makeUIView(context: Context) -> WKWebView {
        webView.navigationDelegate = context.coordinator
        webView.load(URLRequest(url: configuration.loginURL)); return webView
    }
    func updateUIView(_ uiView: WKWebView, context: Context) { }
    final class Coordinator: NSObject, WKNavigationDelegate {
        let hosts: Set<String>
        let onError: (String) -> Void
        init(hosts: Set<String>, onError: @escaping (String) -> Void) { self.hosts = hosts; self.onError = onError }
        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = navigationAction.request.url,
                  allowed(url, topLevel: navigationAction.targetFrame?.isMainFrame != false) else {
                onError("This sign-in page tried to open a website outside the source’s declared access.")
                decisionHandler(.cancel); return
            }
            decisionHandler(.allow)
        }
        func webView(_ webView: WKWebView, decidePolicyFor navigationResponse: WKNavigationResponse, decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
            guard let url = navigationResponse.response.url, allowed(url, topLevel: navigationResponse.isForMainFrame) else { decisionHandler(.cancel); return }
            decisionHandler(.allow)
        }
        private func allowed(_ url: URL, topLevel: Bool) -> Bool {
            // Website HTTPS resources/child frames remain in this ephemeral browser.
            // Only top-level pages are source-host scoped; third-party cookies never
            // become the independently verified/persisted source session.
            guard var parts = URLComponents(url: url, resolvingAgainstBaseURL: false), let host = url.host else { return false }
            parts.fragment = nil
            guard let networkURL = parts.url else { return false }
            return (try? SourceURLPolicy.validate(networkURL, hosts: topLevel ? hosts : [host])) != nil
        }
        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
            guard (error as NSError).code != NSURLErrorCancelled else { return }
            onError("The source sign-in page could not load. Try again later.")
        }
    }
}
