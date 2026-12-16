import SwiftUI

/// Uses the same environment-provided defaults in setup and in Storage and Display.
struct SideStoreUpdatePreference: View {
    @Environment(\.listenerPalette) private var palette
    @AppStorage(SideStoreUpdates.preferenceKey) private var enabled = false
    var body: some View {
        if SideStoreChannel.current != .disabled {
            Toggle(isOn: $enabled) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Show app updates")
                    Text("Check kvekk.no when you open Profile.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                }
            }
            .accessibilityIdentifier("sideStore.enabled")
        }
    }
}

struct SideStoreUpdateNotice: View {
    @Environment(\.listenerPalette) private var palette
    let release: SideStoreRelease
    @State private var expanded = false
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Button {
                expanded.toggle()
            } label: {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(alignment: .firstTextBaseline) {
                        Text("Kvekk \(release.version) is available").font(.headline)
                        Spacer(minLength: 8)
                        Image(systemName: expanded ? "chevron.up" : "chevron.down")
                            .font(.subheadline).foregroundStyle(palette.onSurfaceVariant).accessibilityHidden(true)
                    }
                    Text(verbatim: release.notes).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                        .lineLimit(expanded ? nil : 2).fixedSize(horizontal: false, vertical: true)
                }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("sideStore.notes")
            .accessibilityValue(expanded ? "Expanded" : "Collapsed")
            .accessibilityHint(expanded ? "Collapse release notes" : "Read all release notes")
            Link(destination: SideStoreUpdates.setupURL) {
                HStack(spacing: 6) {
                    Text("Update with SideStore")
                    Image(systemName: "arrow.up.right").accessibilityHidden(true)
                }
                .font(.subheadline.weight(.semibold)).foregroundStyle(palette.primary)
                .frame(minHeight: 44, alignment: .leading).contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .disabled(SideStoreChannel.current != .sidestore)
            .accessibilityIdentifier("sideStore.setup")
        }
        .padding(.top, 6)
    }
}

struct SideStoreUpdateSettings: View {
    @Environment(\.listenerPalette) private var palette
    @Environment(\.listenerPreferences) private var preferences
    @Environment(\.scenePhase) private var scenePhase
    @State private var status: SideStoreUpdateStatus = .idle
    @State private var checking = false

    var body: some View {
        if SideStoreChannel.current != .disabled {
            Section("App updates") {
                SideStoreUpdatePreference()
                Button("Check for updates") { checking = true }
                    .disabled(checking || scenePhase != .active)
                    .accessibilityIdentifier("sideStore.check")
                switch status {
                case .idle: EmptyView()
                case .checking: ProgressView("Checking for updates…")
                case .unpublished: Text("The public iPhone release list isn’t available yet.").foregroundStyle(palette.onSurfaceVariant)
                case .unavailable: Text("Couldn’t check for iPhone updates. Try again later.").foregroundStyle(palette.onSurfaceVariant)
                case .current: Text("No newer iPhone version is available.").foregroundStyle(palette.onSurfaceVariant)
                case .newer(let release): SideStoreUpdateNotice(release: release).id(release.version)
                }
            }
            .task(id: checking && scenePhase == .active) {
                guard checking, scenePhase == .active else {
                    if checking { status = .idle; checking = false }
                    return
                }
                status = .checking
                let result = await SideStoreUpdates.check(manual: true, enabled: false, active: scenePhase == .active,
                                                          defaults: preferences)
                guard !Task.isCancelled else { return }
                status = result
                checking = false
            }
        }
    }
}
