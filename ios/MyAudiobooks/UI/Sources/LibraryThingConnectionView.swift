import SwiftUI

struct LibraryThingConnectionView: View {
    @Environment(LibraryThingService.self) private var service
    @State private var key = ""
    @State private var error: String?
    @State private var disconnect = false
    var body: some View {
        ListenerFlow {
            Section("Recommendations") {
                Text("Optional recommendations use ISBNs for two books you liked. Titles, local identifiers and browsing events are not sent to LibraryThing. Open Library identifies the ISBNs and returned editions.")
                if service.configured {
                    Toggle("Use LibraryThing Recommendations", isOn: Binding(get: { service.enabled }, set: { service.setEnabled($0) }))
                    Button("Disconnect", role: .destructive) { disconnect = true }
                }
                SecureField(service.configured ? "Replacement Personal API Key" : "Personal API Key", text: $key)
                    .textInputAutocapitalization(.never).autocorrectionDisabled().privacySensitive()
                Button("Save Key") {
                    do { try service.saveKey(key); key = ""; error = nil } catch { self.error = error.localizedDescription }
                }.disabled(key.isEmpty)
                Link("LibraryThing API Information", destination: URL(string: "https://www.librarything.com/developer/documentation/multirecommendations")!)
            }
            Section { Text("Free usage is limited to 25 requests per rolling day and one per second. Failed dispatched requests count. Cached recommendations avoid repeating a request; this does not connect or import your LibraryThing member library.").font(.footnote) }
            if let message = error ?? service.error { Section { Text(message).foregroundStyle(.red) } }
        }.navigationTitle("LibraryThing")
            .confirmationDialog("Disconnect LibraryThing?", isPresented: $disconnect, titleVisibility: .visible) {
                Button("Disconnect", role: .destructive) { do { try service.disconnect(); key = "" } catch { self.error = error.localizedDescription } }
                Button("Cancel", role: .cancel) {}
            } message: { Text("The personal key is removed. Saved books and local audio are kept.") }
    }
}
