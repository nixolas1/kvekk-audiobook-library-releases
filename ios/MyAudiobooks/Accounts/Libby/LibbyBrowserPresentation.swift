import SwiftUI
import WebKit

/// Downloads can start inside an existing sheet (account, title or Downloads).
/// Present over that sheet, keeping the reader bound to this app window.
struct LibbyBrowserPresentationHost: UIViewControllerRepresentable {
    @Environment(\.libbyDownloads) private var downloads

    func makeUIViewController(context: Context) -> Presenter { Presenter() }
    func updateUIViewController(_ controller: Presenter, context: Context) { controller.show(downloads?.browser) }
    static func dismantleUIViewController(_ controller: Presenter, coordinator: ()) { controller.show(nil) }

    final class Presenter: UIViewController {
        private var current: UUID?
        private var modal: UIViewController?
        private var presentation: Task<Void, Never>?

        func show(_ session: LibbyBrowserSession?) {
            guard session?.id != current else { return }
            current = session?.id
            presentation?.cancel()
            modal?.dismiss(animated: false)
            modal = nil
            guard let session else { return }
            presentation = Task { @MainActor [weak self] in
                for _ in 0..<50 {
                    guard !Task.isCancelled, let self, self.current == session.id else { return }
                    if var presenter = self.view.window?.rootViewController {
                        while let above = presenter.presentedViewController { presenter = above }
                        if presenter.viewIfLoaded?.window != nil && !presenter.isBeingDismissed && !presenter.isBeingPresented {
                            let modal = UIHostingController(rootView: LibbyBrowserPreparationView(session: session))
                            modal.modalPresentationStyle = .overFullScreen
                            modal.isModalInPresentation = true
                            self.modal = modal
                            presenter.present(modal, animated: true)
                            return
                        }
                    }
                    try? await Task.sleep(for: .milliseconds(100))
                }
                if !Task.isCancelled { session.cancel() }
            }
        }
    }
}

private struct LibbyBrowserPreparationView: View {
    let session: LibbyBrowserSession
    var body: some View {
        NavigationStack {
            ZStack {
                if let view = session.webView {
                    LibbyOfficialPage(view: view)
                        .allowsHitTesting(session.signingIn)
                        .accessibilityHidden(!session.signingIn)
                }
                if !session.signingIn {
                    Color(uiColor: .systemBackground).ignoresSafeArea()
                    VStack(spacing: 16) {
                        Text(session.loan.title).font(.headline).multilineTextAlignment(.center)
                        if let library = session.loan.libraryName { Text(library).font(.subheadline).foregroundStyle(.secondary) }
                        if session.totalParts > 0 {
                            ProgressView(value: Double(session.preparedParts), total: Double(session.totalParts))
                                .accessibilityLabel("Preparing audio")
                        } else if !session.needsSignIn { ProgressView() }
                        Text(session.message).multilineTextAlignment(.center)
                        if session.needsSignIn {
                            Button("Sign in to Libby") { session.signIn() }.listenerProminent()
                        }
                    }.padding(24)
                }
            }
            .navigationTitle(session.signingIn ? "Sign in to Libby" : "Prepare download")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel", role: .cancel) { session.cancel() } }
            }
        }.interactiveDismissDisabled()
    }
}

private struct LibbyOfficialPage: UIViewRepresentable {
    let view: WKWebView
    func makeUIView(context: Context) -> WKWebView { view }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}
