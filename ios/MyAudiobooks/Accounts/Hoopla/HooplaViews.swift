import SwiftUI

struct HooplaAccountView: View {
    @Environment(\.listenerPalette) private var palette
    let provider: HooplaProvider
    @Environment(\.scenePhase) private var scenePhase
    @State private var email = ""
    @State private var password = ""
    @State private var connecting: Task<Void, Never>?
    @State private var disconnecting = false
    @State private var reconnecting = false
    @State private var error: HooplaError?
    @State private var actionMessage: String?
    @State private var refreshTask: Task<Void, Never>?

    var body: some View {
        ListenerFlow {
            if provider.patron == nil || reconnecting {
                Section {
                    TextField("Email", text: $email)
                        .keyboardType(.emailAddress).textContentType(.username)
                        .textInputAutocapitalization(.never).autocorrectionDisabled().privacySensitive()
                    SecureField("Password", text: $password)
                        .textContentType(.password).privacySensitive()
                        .onSubmit { if canSignIn { signIn() } }
                    Button("Sign in to Hoopla", action: signIn).disabled(!canSignIn)
                    if reconnecting {
                        Button("Cancel", role: .cancel) { password = ""; reconnecting = false; error = nil }
                            .disabled(provider.isSigningIn)
                    }
                } header: {
                    Text("Connect your library card")
                } footer: {
                    Text("Kvekk keeps your connection in Keychain and discards your password after sign-in.")
                }
                if provider.isSigningIn { ProgressView("Signing in…") }
            } else {
                Section {
                    HooplaCardPicker(provider: provider, error: $error)
                    Button("Refresh loans", systemImage: "arrow.clockwise") {
                        refreshTask?.cancel()
                        refreshTask = Task { await loadLoans(reloadCards: true) }
                    }.disabled(provider.isBusy)
                    if let counts = provider.shelf?.allowance.summary {
                        Text(counts).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                    }
                } header: {
                    Text("Connection")
                }
            }
            if let error = error ?? provider.storageError {
                Section {
                    Text(error.localizedDescription).foregroundStyle(.red)
                    if provider.patron != nil, !reconnecting, error == .signIn || error == .changed {
                        Button("Sign in again") { reconnecting = true; self.error = nil }
                    }
                }
            }
            if provider.patron != nil, !reconnecting {
                Section("Audiobook loans") {
                    if provider.isRefreshing { ProgressView("Refreshing loans…") }
                    if provider.isMutating { ProgressView("Checking your loan…") }
                    if let shelf = provider.shelf {
                        if shelf.loans.isEmpty && !provider.isRefreshing {
                            Text("No audiobooks borrowed on this card. Find a title in Explore to borrow it.")
                                .foregroundStyle(palette.onSurfaceVariant)
                        }
                        ForEach(shelf.loans) { loan in
                            VStack(alignment: .leading, spacing: 4) {
                                Text(loan.book.title).font(.headline)
                                Text(loan.book.author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                                HooplaActions(provider: provider, offer: loan, message: $actionMessage)
                                HooplaLink(book: loan.book)
                            }
                            .buttonStyle(.borderless).padding(.vertical, 4).privacySensitive()
                        }
                    }
                }
            }
            Section {
                Link("Open Hoopla website", destination: HooplaID.accountURL)
                if provider.patron != nil, !reconnecting {
                    Button("Disconnect Hoopla", role: .destructive) { disconnecting = true }
                        .disabled(provider.isMutating)
                }
            } footer: {
                Text("Use Hoopla to listen or download for offline listening.")
            }
        }
        .navigationTitle("Hoopla").navigationBarTitleDisplayMode(.inline)
        .task(id: provider.scope) {
            if provider.patron != nil, provider.shelf == nil { await loadLoans(reloadCards: false) }
        }
        .onChange(of: scenePhase) { _, phase in if phase == .background { password = "" } }
        .onDisappear { connecting?.cancel(); refreshTask?.cancel(); password = ""; email = "" }
        .confirmationDialog("Disconnect Hoopla?", isPresented: $disconnecting, titleVisibility: .visible) {
            Button("Disconnect", role: .destructive) {
                do { try provider.disconnect(); error = nil }
                catch { self.error = .storage }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This removes the connection from this iPhone. You keep your loans and saved books.")
        }
        .modifier(HooplaFeedback(message: $actionMessage))
    }

    private var canSignIn: Bool {
        !provider.isBusy && !email.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !password.isEmpty
    }

    private func loadLoans(reloadCards: Bool) async {
        let expected = provider.scope
        error = nil
        do { try await provider.refresh(reloadCards: reloadCards) }
        catch is CancellationError { }
        catch {
            if !Task.isCancelled, expected == provider.scope { self.error = error as? HooplaError ?? .network }
        }
    }

    private func signIn() {
        let submitted = password
        password = ""
        error = nil
        connecting = Task {
            defer { connecting = nil }
            do {
                try await provider.signIn(email: email, password: submitted)
                email = ""
                reconnecting = false
            } catch is CancellationError { }
            catch { self.error = error as? HooplaError ?? .signIn }
        }
    }
}

private struct HooplaCardPicker: View {
    @Environment(\.listenerPalette) private var palette
    let provider: HooplaProvider
    @Binding var error: HooplaError?

    var body: some View {
        if let patron = provider.patron {
            if provider.patrons.count > 1 {
                Picker("Library card", selection: Binding(get: { patron.id }, set: { id in
                    do { try provider.selectPatron(id); error = nil }
                    catch { self.error = error as? HooplaError ?? .changed }
                })) {
                    ForEach(provider.patrons) { card in
                        Text(provider.cardName(card)).tag(card.id)
                    }
                }
                .pickerStyle(.menu).disabled(provider.isMutating || provider.isSigningIn)
            } else {
                Label(patron.library, systemImage: "creditcard")
                    .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
            }
        }
    }
}

struct HooplaOfferView: View {
    @Environment(\.listenerPalette) private var palette
    let provider: HooplaProvider
    let book: SourceBook
    @State private var offer: HooplaOffer?
    @State private var showAccount = false
    @State private var error: HooplaError?
    @State private var actionMessage: String?
    @State private var retry = UUID()

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if provider.patron != nil {
                HooplaCardPicker(provider: provider, error: $error)
                if let error {
                    Text(error.localizedDescription).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                    if error == .signIn || error == .changed {
                        Button("Manage Hoopla") { showAccount = true }
                    } else {
                        Button("Check again") { retry = UUID() }
                    }
                } else if provider.isMutating {
                    ProgressView("Checking your loan…")
                } else if let offer, offer.scope == provider.scope, offer.id == book.bookID {
                    HooplaActions(provider: provider, offer: offer, message: $actionMessage)
                } else {
                    ProgressView("Checking this card…")
                }
            } else {
                Button("Sign in to borrow") { showAccount = true }.buttonStyle(.bordered)
            }
            HooplaLink(book: book)
        }
        .task(id: provider.scope.uuidString + retry.uuidString) {
            offer = nil
            error = nil
            guard provider.patron != nil else { return }
            do { offer = try await provider.offer(for: book) }
            catch is CancellationError { }
            catch { if !Task.isCancelled { self.error = error as? HooplaError ?? .network } }
        }
        .sheet(isPresented: $showAccount) {
            NavigationStack {
                HooplaAccountView(provider: provider)
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showAccount = false } } }
            }
        }
        .modifier(HooplaFeedback(message: $actionMessage))
    }
}

private struct HooplaLink: View {
    let book: SourceBook

    var body: some View {
        if book.sourceID == "hoopla", let url = HooplaID.product(book.bookID) {
            Link(destination: url) {
                Label("Open in Hoopla", systemImage: "arrow.up.right.square").frame(minHeight: 44)
            }
            .accessibilityHint("Listen or manage this title in Hoopla.")
        }
    }
}

private struct HooplaActions: View {
    @Environment(\.listenerPalette) private var palette
    let provider: HooplaProvider
    let offer: HooplaOffer
    @Binding var message: String?
    @State private var pending: HooplaConfirmation?

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            switch offer.access {
            case .borrowable(let license):
                if provider.shelf?.allowance.permits(license) == false {
                    Text("No \(license.rawValue.lowercased()) borrows left on this card.").font(.subheadline)
                } else {
                    Button(license == .instant ? "Borrow instantly" : "Borrow with Flex") { prepare(.borrow) }
                        .listenerProminent().controlSize(.large)
                }
            case .borrowed(let loan):
                if loan.dueAt > Date() {
                    Text("Due \(loan.dueAt.formatted(date: .abbreviated, time: .omitted))")
                        .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                    HStack(spacing: 16) {
                        if loan.renewable {
                            Button { prepare(.renew) } label: {
                                Text("Renew").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
                            }
                            .accessibilityLabel("Renew \(offer.book.title)")
                        }
                        Button(role: .destructive) { prepare(.returnLoan) } label: {
                            Text("Return").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
                        }
                        .accessibilityLabel("Return \(offer.book.title)")
                    }
                } else {
                    Text("This loan has expired.").font(.subheadline)
                }
            case .unknown:
                Text("Check availability in Hoopla.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
            }
        }
        .disabled(provider.isBusy || offer.scope != provider.scope)
        .confirmationDialog(pending.map { "\($0.action.rawValue) “\($0.title)”?" } ?? "Hoopla",
                            isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } }),
                            titleVisibility: .visible, presenting: pending) { choice in
            Button(choice.action.rawValue, role: choice.action == .returnLoan ? .destructive : nil) {
                Task {
                    do { try await provider.confirm(choice) }
                    catch { message = (error as? HooplaError ?? .unconfirmed).localizedDescription }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: { choice in
            switch choice.action {
            case .borrow: Text("This may use a borrow from \(choice.cardName). Listen in Hoopla.")
            case .renew: Text("Renewing may use another borrow from \(choice.cardName).")
            case .returnLoan: Text("Returning this loan to \(choice.cardName) ends access now.")
            }
        }
    }

    private func prepare(_ action: HooplaAction) {
        do { pending = try provider.confirmation(for: action, offer: offer) }
        catch { message = (error as? HooplaError ?? .changed).localizedDescription }
    }
}

private struct HooplaFeedback: ViewModifier {
    @Binding var message: String?

    func body(content: Content) -> some View {
        content.alert("Check your Hoopla loans", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(message ?? "") }
    }
}
