import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct LibbyAccountView: View {
    @Environment(\.listenerPalette) private var palette
    @Environment(LibbyAccountService.self) private var account
    @Environment(\.scenePhase) private var scenePhase
    @State private var lookup: Task<Void, Never>?
    @State private var disconnecting: LibbyAccountSummary?
    @State private var localError: String?

    var body: some View {
        ListenerFlow {
            if account.connectionUnreadable {
                Section {
                    Text(account.errorMessage ?? LibbyError.connectionUnreadable.localizedDescription).foregroundStyle(.red)
                    Button("Try again") { account.restoreConnections(); refresh() }
                }
            } else {
                if account.isConnected {
                    Section {
                        HStack {
                            if account.failedAccountIDs.isEmpty {
                                Label("Libby connected", systemImage: "checkmark.circle")
                            } else {
                                Label("Refresh needed", systemImage: "exclamationmark.circle")
                            }
                            Spacer()
                            Button("Refresh") { refresh() }
                                .buttonStyle(.borderless)
                                .accessibilityLabel("Refresh Libby loans")
                                .disabled(account.isBusy)
                        }
                        if account.activity == .refreshing {
                            HStack {
                                ProgressView("Refreshing loans…")
                                Spacer()
                                Button("Cancel", role: .cancel) { cancel() }.buttonStyle(.borderless)
                            }
                        }
                    }
                }
                if let message = localError ?? account.errorMessage { Section { Text(message).foregroundStyle(.red) } }
                if !account.isConnected || account.activity == .pairing { pairing }
                if account.isConnected {
                    LibbyLoanSection()
                    if !account.holds.isEmpty { holdSection }
                    connections
                    if account.activity != .pairing { pairing }
                }
            }
            LibbyDownloadsSection()
            LibbyDownloadPreferencesView()
        }
        .navigationTitle("Libby")
        .task { if account.isConnected, !account.isBusy { await account.refresh() } }
        .onChange(of: scenePhase) { _, phase in if phase == .active { refresh() } }
        .onDisappear { lookup?.cancel(); lookup = nil }
        .confirmationDialog("Disconnect this Libby account?",
                            isPresented: Binding(get: { disconnecting != nil }, set: { if !$0 { disconnecting = nil } }),
                            titleVisibility: .visible, presenting: disconnecting) { selected in
            Button("Disconnect", role: .destructive) {
                do { try account.disconnect(accountID: selected.id); localError = nil }
                catch { localError = "Couldn’t remove the saved connection. Try again." }
            }
            Button("Cancel", role: .cancel) {}
        } message: { selected in
            let labels = selected.displayLabels.joined(separator: "\n")
            Text([labels, "This removes the connection from this iPhone. Your loans and saved audio are kept."].filter { !$0.isEmpty }.joined(separator: "\n\n"))
        }
    }

    private var pairing: some View {
        Section(account.isConnected ? "Add another account" : "Connect your library cards") {
            if account.activity == .pairing {
                if let code = account.pairingCode { LibbyPairingCodeRow(pairing: code).id(code.code) }
                else { ProgressView("Connecting to Libby…") }
                Button("Cancel", role: .cancel) { cancel() }
            } else {
                if !account.isConnected {
                    Text("Get a setup code here, then enter it in Libby under Menu → Copy To Another Device.")
                }
                Button(account.isConnected ? "Connect another Libby account" : "Get setup code") {
                    localError = nil
                    lookup = Task { await account.pair() }
                }.disabled(account.isBusy)
            }
            if !account.isConnected || account.activity == .pairing {
                Link("Open Libby", destination: URL(string: "https://libbyapp.com/")!)
                Link("Libby setup instructions", destination: URL(string: "https://help.libbyapp.com/en-us/6070.htm")!)
            }
        }
    }

    private var connections: some View {
        ForEach(Array(account.accounts.enumerated()), id: \.element.id) { index, connection in
            Section(account.accounts.count == 1 ? "Connected cards" : "Libby account \(index + 1)") {
                if connection.refreshFailed {
                    VStack(alignment: .leading, spacing: 4) {
                        if !connection.displayLabels.isEmpty { Text(connection.displayLabels.joined(separator: ", ")) }
                        Text("Couldn’t refresh this account. Refresh loans or connect it again.").foregroundStyle(palette.onSurfaceVariant)
                    }
                } else if connection.cards.isEmpty && !account.isBusy {
                    Text("Libby shared no cards. Connect this account again.").foregroundStyle(palette.onSurfaceVariant)
                }
                ForEach(connection.cards) { card in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(card.libraryLabel).font(.headline)
                        Text(cardDetails(card)).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                    }
                }
                Button("Disconnect account", role: .destructive) { disconnecting = connection }
                    .foregroundStyle(.red)
                    .disabled(account.isBusy)
            }
        }
    }

    private var holdSection: some View {
        Section("Holds") {
            ForEach(account.holds) { hold in
                VStack(alignment: .leading, spacing: 4) {
                    Text(hold.title).font(.headline)
                    Text([hold.card.libraryLabel, hold.card.label, hold.position.map { "#\($0) in line" }]
                        .compactMap { $0 }.joined(separator: " · ")).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                }
            }
        }
    }

    private func cardDetails(_ card: LibbyCard) -> String {
        var parts = [account.cardLabel(card, among: account.cards)]
        if let count = card.counts["loan"], let limit = card.limits["loan"] { parts.append("\(count)/\(limit) loans") }
        if let count = card.counts["hold"], let limit = card.limits["hold"] { parts.append("\(count)/\(limit) holds") }
        if card.isExpired { parts.append("Expired") }
        if card.isSuspended { parts.append("Suspended") }
        return parts.joined(separator: " · ")
    }

    private func refresh() {
        guard account.isConnected, !account.isBusy else { return }
        localError = nil
        lookup = Task { await account.refresh() }
    }

    private func cancel() {
        lookup?.cancel()
        lookup = nil
        account.cancelLookup()
    }
}

private struct LibbyPairingCodeRow: View {
    @Environment(\.listenerPalette) private var palette
    let pairing: LibbyPairingCode
    @State private var copied = false
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("In Libby, open Menu → Copy To Another Device and enter this code.")
            TimelineView(.periodic(from: .now, by: 1)) { context in
                let seconds = Int(ceil(pairing.expiresAt.timeIntervalSince(context.date)))
                if seconds > 0 {
                    HStack(spacing: 12) {
                        Text(String(pairing.code.prefix(4)) + " " + String(pairing.code.suffix(4)))
                            .font(.title2.monospacedDigit().weight(.semibold))
                            .privacySensitive()
                            .accessibilityLabel(pairing.code.map(String.init).joined(separator: " "))
                        Spacer()
                        Button(copied ? "Copied" : "Copy code") {
                            guard pairing.expiresAt > Date() else { return }
                            UIPasteboard.general.setItems([[UTType.utf8PlainText.identifier: pairing.code]],
                                                         options: [.localOnly: true, .expirationDate: pairing.expiresAt])
                            copied = true
                        }.buttonStyle(.bordered)
                    }
                    Text("Waiting for Libby · \(seconds)s left").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                } else {
                    ProgressView("Getting a new code…")
                }
            }
        }
    }
}

private struct LibbyDownloadsKey: EnvironmentKey { static let defaultValue: LibbyDownloadCoordinator? = nil }
extension EnvironmentValues {
    var libbyDownloads: LibbyDownloadCoordinator? {
        get { self[LibbyDownloadsKey.self] }
        set { self[LibbyDownloadsKey.self] = newValue }
    }
}
