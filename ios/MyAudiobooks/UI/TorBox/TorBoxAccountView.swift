import SwiftUI

struct TorBoxAccountView: View {
    @Bindable var service: TorBoxAccountService
    @State private var apiKey = ""
    @State private var working = false
    @State private var message: String?
    @State private var confirmSignOut = false
    var body: some View {
        Form {
            Section {
                Label(service.isSignedIn ? "Connected" : "Not connected", systemImage: service.isSignedIn ? "checkmark.circle" : "key")
                Text("Use TorBox to prepare a magnet transfer, then choose the audio files to save on this phone.").foregroundStyle(.secondary)
            }
            Section(service.isSignedIn ? "Replace API key" : "API key") {
                SecureField("TorBox API key", text: $apiKey)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                    .accessibilityIdentifier("torbox-api-key")
                Button(working ? "Connecting…" : "Connect") {
                    working = true; message = nil
                    Task {
                        defer { working = false }
                        do { try await service.signIn(apiKey: apiKey); apiKey = ""; message = "TorBox connected." }
                        catch { message = error.localizedDescription }
                    }
                }.disabled(working || apiKey.isEmpty).accessibilityIdentifier("torbox-connect")
                Text("Your API key stays in this phone’s Keychain and is excluded from backups.").font(.footnote).foregroundStyle(.secondary)
            }
            if service.isSignedIn {
                Section {
                    NavigationLink("TorBox transfers") { TorBoxTransfersView() }
                    Button("Disconnect TorBox", role: .destructive) { confirmSignOut = true }.disabled(working)
                }
            }
            if let message { Section { Text(message).foregroundStyle(.secondary).accessibilityIdentifier("torbox-account-status") } }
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
