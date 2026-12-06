import SwiftUI

struct ListeningActivityView: View {
    @Bindable var activity: ListeningActivityStore
    let manuallyFinished: Int
    @State private var clear = false
    var body: some View {
        List {
            Section("Listening Time") {
                LabeledContent("Today", value: duration(activity.seconds(since: Calendar.current.startOfDay(for: Date()))))
                LabeledContent("Last 7 Days", value: duration(activity.seconds(since: Date().addingTimeInterval(-7 * 86400))))
                LabeledContent("Last 30 Days", value: duration(activity.seconds(since: Date().addingTimeInterval(-30 * 86400))))
                Text("Tracking since \(activity.trackingSince.formatted(date: .abbreviated, time: .omitted)). Activity stays on this device for up to 365 days and isn’t included in backups.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            Section("Library") {
                LabeledContent("Marked Finished", value: "\(manuallyFinished)")
                Text("Library finished markers are separate from measured listening time.").font(.footnote).foregroundStyle(.secondary)
            }
            Section("Recent Sessions") {
                if activity.sessions.isEmpty { Text("Listening sessions appear after playback makes progress.").foregroundStyle(.secondary) }
                ForEach(activity.sessions.suffix(100).reversed()) { session in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(session.title)
                        Text("\(session.startedAt.formatted(date: .abbreviated, time: .shortened)) · \(duration(session.seconds))").font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
            Section("Privacy") {
                Toggle("Record Listening Activity", isOn: Binding(get: { activity.enabled }, set: { activity.setEnabled($0) }))
                Button("Clear Listening Activity", role: .destructive) { clear = true }
            }
            if let error = activity.errorMessage { Section { Text(error).foregroundStyle(.secondary); Button("Retry Saving") { activity.flush() } } }
        }.navigationTitle("Listening Activity").navigationBarTitleDisplayMode(.inline)
            .onAppear { activity.prune(now: Date()); activity.flush() }
            .confirmationDialog("Clear Listening Activity?", isPresented: $clear, titleVisibility: .visible) {
                Button("Clear Activity", role: .destructive) { activity.clear() }
                Button("Cancel", role: .cancel) {}
            } message: { Text("This clears measured sessions on this device. Books, progress and finished markers are kept.") }
    }
    private func duration(_ seconds: Double) -> String {
        let minutes = Int(max(0, seconds) / 60)
        return seconds == 0 ? "0 min" : minutes == 0 ? "Less than a minute" : minutes < 60 ? "\(minutes) min" : "\(minutes / 60) hr \(minutes % 60) min"
    }
}
