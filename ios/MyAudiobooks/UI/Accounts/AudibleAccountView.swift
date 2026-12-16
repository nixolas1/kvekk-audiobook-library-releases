import SwiftUI

struct AudibleAccountView: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var service: AudibleAccountService
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    var onSave: ((AudibleLibraryItem, AudibleMarket) throws -> Void)? = nil
    @State private var presentedLogin: AudibleLoginAttempt?
    @State private var localError: String?
    @State private var query = ""
    @State private var confirmSignOut = false
    private var visibleItems: [AudibleLibraryItem] {
        query.isEmpty ? service.library : service.library.filter {
            $0.title.localizedCaseInsensitiveContains(query) || $0.author.localizedCaseInsensitiveContains(query)
        }
    }
    var body: some View {
        ListenerFlow {
            Section("Account") {
                Picker("Marketplace", selection: Binding(get: { service.market.id }, set: { id in
                    guard let market = AudibleMarket.all.first(where: { $0.id == id }) else { return }
                    do { try service.selectMarket(market); query = ""; localError = nil } catch { localError = "The saved account could not be opened." }
                })) {
                    ForEach(AudibleMarket.all) { market in Text(market.label).tag(market.id) }
                }.pickerStyle(.navigationLink).disabled(service.isWorking)
                Text(service.isSignedIn ? "Signed in on this iPhone" : "Not signed in")
                    .foregroundStyle(palette.onSurfaceVariant)
                Button(service.isSignedIn ? "Sign in again" : "Sign in to Audible") {
                    do { localError = nil; presentedLogin = try service.beginLogin() }
                    catch { localError = (error as? AudibleError)?.localizedDescription ?? "Sign-in could not start." }
                }.disabled(service.isWorking).accessibilityIdentifier("audible-sign-in")
                if service.isSignedIn {
                    Button("Refresh Audible library", systemImage: "arrow.clockwise") {
                        Task { do { try await service.refreshLibrary() } catch { } }
                    }.disabled(service.isWorking).accessibilityIdentifier("audible-refresh-library")
                    Button("Sign out", role: .destructive) {
                        confirmSignOut = true
                    }.foregroundStyle(.red).disabled(service.isWorking)
                }
            }
            if service.isWorking { ProgressView("Connecting to Audible…") }
            if let message = localError ?? service.errorMessage { Text(message).foregroundStyle(.red).accessibilityIdentifier("audible-error") }
            if let notice = service.notice { Text(notice).foregroundStyle(palette.onSurfaceVariant) }
            Section {
                Text("Sign-in takes place on Amazon’s website. This app stores device credentials in this iPhone’s Keychain, not your Amazon password. Sign-out preserves books already saved in your library.")
                Text("Some Audible titles aren’t supported yet. The app checks availability when you download.")
            }.font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            if service.isSignedIn {
                Section("Audible library · \(service.library.count)") {
                    if service.library.isEmpty {
                        Text("Refresh to load this marketplace’s library. Existing books are preserved if a refresh fails.").foregroundStyle(palette.onSurfaceVariant)
                    }
                    ForEach(visibleItems) { item in
                        NavigationLink {
                            let recording = recording(item)
                            SourceDetailView(group: SourceGroup(id: recording.workKey, offers: [recording]), catalog: catalog, store: store)
                        } label: {
                            VStack(alignment: .leading, spacing: 5) {
                                Text(item.title).font(.headline)
                                Text(item.author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                                if item.isPlayable == false { Text("Audible reports this title is not playable").font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                            }.padding(.vertical, 4)
                        }
                    }
                }
            }
        }
        .navigationTitle("Audible").navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "Search loaded Audible library")
        .confirmationDialog("Sign out of Audible?", isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button("Sign out", role: .destructive) {
                Task { do { try await service.signOut() } catch { localError = "Secure sign-out failed. Your account was preserved." } }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Your saved books and downloaded audio stay on this iPhone.") }
        .sheet(item: $presentedLogin, onDismiss: { service.cancelLogin() }) { attempt in
            AudibleLoginView(attempt: attempt, onCancel: { presentedLogin = nil }, onReturn: { url in
                // Dismiss before awaiting; completeLogin atomically consumes the captured attempt first.
                Task {
                    do { try await service.completeLogin(callbackURL: url, attemptID: attempt.id); localError = nil }
                    catch { localError = (error as? AudibleError)?.localizedDescription ?? "Sign-in could not complete." }
                    presentedLogin = nil
                }
            })
        }
    }
    private func recording(_ item: AudibleLibraryItem) -> SourceBook {
        var book = SourceBook(sourceID: AudibleCatalog.sourceID, bookID: item.id, title: item.title, author: item.author,
            summary: item.summary, coverURL: item.coverURL?.absoluteString, series: item.series, narrator: item.narrator,
            releaseDate: item.releaseDate, durationSeconds: item.durationSeconds ?? 0, sizeBytes: 0,
            price: nil, availability: item.isPlayable == false ? "Audible reports this title is not playable" : "In your Audible library", tags: [])
        book.sourceMarketplace = service.market.id
        book.sourceURL = "https://www.audible." + service.market.domain + "/pd/" + item.id
        return book
    }

}
