import SwiftUI

struct TorBoxAccountView: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var service: TorBoxAccountService
    var onConnected: (() -> Void)? = nil
    @State private var apiKey = ""
    @State private var working = false
    @State private var message: String?
    @State private var confirmSignOut = false
    var body: some View {
        ListenerFlow {
            Section {
                Label(service.isSignedIn ? "Connected" : "Not connected", systemImage: service.isSignedIn ? "checkmark.circle" : "key")
                Text("Connecting selects TorBox for new torrent downloads. You can switch back to this phone in Profile under Downloads.").foregroundStyle(palette.onSurfaceVariant)
            }
            Section(service.isSignedIn ? "Replace API key" : "API key") {
                SecureField("TorBox API key", text: $apiKey)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                    .accessibilityIdentifier("torbox-api-key")
                Button(working ? "Connecting…" : "Connect") {
                    working = true; message = nil
                    Task {
                        defer { working = false }
                        do { try await service.signIn(apiKey: apiKey); apiKey = ""; message = "TorBox connected."; onConnected?() }
                        catch { message = error.localizedDescription }
                    }
                }.disabled(working || apiKey.isEmpty).accessibilityIdentifier("torbox-connect")
                Text("Your API key stays in this phone’s Keychain and is excluded from backups.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
            if service.isSignedIn {
                Section {
                    NavigationLink("TorBox transfers") { TorBoxTransfersView() }
                    Button("Disconnect TorBox", role: .destructive) { confirmSignOut = true }
                        .foregroundStyle(.red).disabled(working)
                }
            }
            if let message { Section { Text(message).foregroundStyle(palette.onSurfaceVariant).accessibilityIdentifier("torbox-account-status") } }
        }.navigationTitle("TorBox").navigationBarTitleDisplayMode(.inline)
            .confirmationDialog("Disconnect TorBox?", isPresented: $confirmSignOut, titleVisibility: .visible) {
                Button("Disconnect", role: .destructive) {
                    do { try service.signOut(); message = "TorBox disconnected." }
                    catch { message = error.localizedDescription }
                }
            } message: { Text("Your library and downloaded audio stay here. Unfinished transfers will pause.") }
            .onDisappear { apiKey = "" }
    }
}
