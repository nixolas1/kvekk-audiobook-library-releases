import SwiftUI

@MainActor private func updatePlayer(_ player: PlaybackService, _ change: (inout PlaybackPreferences) -> Void) {
    var value = player.preferences; change(&value); player.applyPreferences(value)
}
private struct ListeningSettingsSheet<Content: View>: View {
    @Environment(\.listenerPalette) private var palette
    let title: String
    let onClose: () -> Void
    var nativeControlColors = false
    @ViewBuilder let content: () -> Content
    var body: some View {
        NavigationStack {
            ListenerFlow(nativeControlColors: nativeControlColors, content: content)
                .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close", systemImage: "xmark", action: onClose).labelStyle(.iconOnly).foregroundStyle(palette.primary) } }
        }
        .tint(palette.primary)
        .presentationBackground(palette.background)
        .presentationDragIndicator(.visible)
    }
}
struct PlayerTitleAndAuthorToggle: View {
    let player: PlaybackService
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        Toggle("Show title and author", isOn: Binding(
            get: { !player.preferences.hideNowPlayingMetadata },
            set: { player.setHideNowPlayingMetadata(!$0) }
        ))
        Text("Turn this off to give the cover more space.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
    }
}

struct PlaybackSpeedPanel: View {
    @Bindable var player: PlaybackService
    let onClose: () -> Void
    let onSleep: () -> Void
    @State private var draft = 1.0
    @State private var editingSpeed = false
    private func applySpeed(_ speed: Double) {
        if !player.sleepModeActive { player.setRate(Float(speed)) }
        draft = Double(player.effectiveRate)
    }
    var body: some View {
        ListeningSettingsSheet(title: "Playback Speed", onClose: onClose) {
            Section {
                LabeledContent("Speed", value: PlayerTimePresentation.speedLabel(draft))
                PlayerSlider(value: $draft, in: 0.5...Double(player.maximumRate), step: 0.05, onEditingChanged: { editing in
                    editingSpeed = editing
                    if !editing { applySpeed(draft) }
                })
                    .accessibilityLabel("Playback Speed").accessibilityValue(PlayerTimePresentation.speedLabel(draft))
            }.disabled(player.sleepModeActive)
            Section("Presets") {
                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 8) {
                    ForEach(PlayerSettingChoices.speeds, id: \.self) { speed in
                        Button { applySpeed(speed) } label: {
                            HStack(spacing: 8) {
                                Text(PlayerTimePresentation.speedLabel(speed))
                                if abs(Double(player.effectiveRate) - speed) < 0.01 { Image(systemName: "checkmark") }
                            }.frame(maxWidth: .infinity, minHeight: 44).contentShape(Rectangle())
                        }.buttonStyle(.bordered).disabled(player.sleepModeActive)
                            .accessibilityAddTraits(abs(Double(player.effectiveRate) - speed) < 0.01 ? .isSelected : [])
                    }
                }.padding(.vertical, 4)
            }
            if player.sleepModeActive { Section { Text("Sleep mode controls the pace while the timer is running."); Button("Open Sleep Settings", action: onSleep).frame(minHeight: 44) } }
        }.onChange(of: player.effectiveRate, initial: true) { _, value in draft = Double(value) }
            .onChange(of: player.maximumRate) { _, _ in draft = Double(player.effectiveRate) }
            .onChange(of: draft) { _, value in
                if !editingSpeed && abs(Float(value) - player.effectiveRate) > 0.0001 { applySpeed(value) }
            }
    }
}
struct SleepTimerPanel: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var player: PlaybackService
    let onClose: () -> Void
    @State private var minutes = 30
    @State private var chapterSelected = false
    @State private var chaptersAhead = 1
    @State private var rejected = false
    @State private var initialized = false

    var body: some View {
        let options = player.sleepChapterOptions
        ListeningSettingsSheet(title: "Sleep Timer", onClose: onClose, nativeControlColors: true) {
            if player.sleepTarget != nil {
                Section {
                    if let remaining = player.sleepRemainingSeconds {
                        LabeledContent {
                            Text(clockLabel(Double(remaining))).monospacedDigit().foregroundStyle(palette.onSurfaceVariant)
                        } label: {
                            Text(runningLabel(options)).foregroundStyle(palette.onSurface)
                        }
                    } else if player.sleepExpired { Text("Sleep timer finished") }
                    if player.canSnooze {
                        Button("Snooze") { player.snoozeSleep() }.foregroundStyle(palette.primary).frame(minHeight: 44)
                    }
                    if player.sleepExpired, let start = player.sleepStart {
                        Button("Return to Timer Start") { player.returnTo(start); onClose() }.foregroundStyle(palette.primary).frame(minHeight: 44)
                    }
                    Button(player.sleepExpired ? "Dismiss Timer" : "Cancel Timer") {
                        player.setSleep(minutes: nil)
                    }.foregroundStyle(palette.primary).frame(minHeight: 44)
                } header: {
                    Text("Current Timer").foregroundStyle(palette.onSurfaceVariant)
                }
            }
            Section {
                Picker("Stop Playing After", selection: $chapterSelected) {
                    Text("Duration").tag(false)
                    Text("End of chapter").tag(true)
                }.pickerStyle(.segmented).onChange(of: chapterSelected) { _, _ in rejected = false }
                if chapterSelected { chapterControls(options) }
                else {
                    Picker("Duration", selection: $minutes) {
                        ForEach(PlayerSettingChoices.sleepMinutes, id: \.self) { Text("\($0) minutes").tag($0) }
                    }
                    Button(player.sleepRemainingSeconds == nil ? "Start Timer" : "Update Timer") {
                        updatePlayer(player) { $0.sleepMinutes = minutes }
                        player.setSleep(minutes: minutes)
                        onClose()
                    }.foregroundStyle(palette.primary).frame(minHeight: 44)
                }
            }
            Section {
                Toggle("Sleep Mode", isOn: Binding(get: { player.preferences.sleepModeEnabled }, set: { value in updatePlayer(player) { $0.sleepModeEnabled = value } }))
                NavigationLink {
                    ListenerFlow { SleepModeControls(player: player) }.navigationTitle("Sleep Mode").navigationBarTitleDisplayMode(.inline)
                } label: { Label("Sleep Mode Settings", systemImage: "slider.horizontal.3") }
            } footer: {
                Text(player.chargingSleepActive
                     ? "This charging timer uses Sleep Mode for this session. Your saved choice applies to manual timers."
                     : "Use a separate speed and pitch while a sleep timer runs. Normal settings return afterwards.")
                    .foregroundStyle(palette.onSurfaceVariant)
            }
        }.onAppear {
            guard !initialized else { return }
            initialized = true
            minutes = PlayerSettingChoices.sleepMinutes[PlayerSettingChoices.nearestIndex(player.preferences.sleepMinutes, in: PlayerSettingChoices.sleepMinutes)]
            if case .chapter(let boundary) = player.sleepTarget, !player.sleepExpired {
                chapterSelected = true
                chaptersAhead = (options.firstIndex { $0.boundary == boundary } ?? 0) + 1
            }
        }
    }

    private func runningLabel(_ options: [SleepChapterOption]) -> String {
        guard case .chapter(let boundary) = player.sleepTarget else { return "Stops In" }
        if let index = options.firstIndex(where: { $0.boundary == boundary }) {
            return index == 0 ? "End of Chapter" : "After \(index + 1) Chapters"
        }
        return "Chapter Timer"
    }

    @ViewBuilder private func chapterControls(_ options: [SleepChapterOption]) -> some View {
        if rejected {
            Label("Chapter end changed. Try again or choose a duration.", systemImage: "exclamationmark.circle")
                .foregroundStyle(.red).accessibilityIdentifier("sleep-chapter-rejected")
        }
        if !options.isEmpty {
            let count = min(chaptersAhead, options.count)
            let selected = options[count - 1]
            let index = selected.boundary.chapterIndex
            let title = player.chapterTitles.indices.contains(index) ? player.chapterTitles[index] : "Chapter \(index + 1)"
            Stepper(value: Binding(get: { count }, set: { chaptersAhead = $0; rejected = false }), in: 1...options.count) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(count == 1 ? "Current chapter" : "\(count) chapters")
                        .foregroundStyle(palette.onSurface)
                    if count < options.count {
                        Text("Next chapter · \(clockLabel(options[count].chapterTime))")
                            .font(.caption).foregroundStyle(palette.onSurfaceVariant)
                    } else {
                        Text(count == SleepChapterClock.limit ? "Up to \(count) chapters" : "Last chapter")
                            .font(.caption).foregroundStyle(palette.onSurfaceVariant)
                    }
                }
            }
            .accessibilityIdentifier("sleep-chapter-count")
            .accessibilityValue(options.count == 1 ? "1 of 1 chapter" : "\(count) of \(options.count) chapters")
            VStack(alignment: .leading, spacing: 4) {
                Text("About \(clockLabel(selected.remaining)) left").font(.headline).monospacedDigit()
                Text("After \(title)").font(.subheadline).foregroundStyle(palette.onSurfaceVariant).fixedSize(horizontal: false, vertical: true)
            }
            Button(count == 1 ? "Stop at End of Chapter" : "Stop After \(count) Chapters") {
                if player.setChapterSleep(selected.boundary) { onClose() }
                else { rejected = true }
            }.foregroundStyle(palette.primary).frame(minHeight: 44).accessibilityIdentifier("sleep-start-chapter")
        } else {
            if player.chapterLoading { ProgressView("Looking for Chapters") }
            else { Text("No upcoming chapter end is available.").foregroundStyle(palette.onSurfaceVariant) }
        }
        if rejected || options.isEmpty {
            Button("Choose Duration") { chapterSelected = false }.foregroundStyle(palette.primary).frame(minHeight: 44)
        }
    }
}
private struct SleepModeControls: View {
    @Bindable var player: PlaybackService
    var body: some View {
        Section("Sleep Speed") {
            Text(PlayerTimePresentation.speedLabel(Double(player.preferences.sleepRate))).monospacedDigit()
            PlayerSlider(value: Binding(get: { Double(player.preferences.sleepRate) }, set: { value in updatePlayer(player) { $0.sleepRate = Float(value) } }), in: 0.65...1)
                .accessibilityLabel("Sleep Speed").accessibilityValue(PlayerTimePresentation.speedLabel(Double(player.preferences.sleepRate)))
        }
        Section("Sleep Pitch") {
            Text(String(format: "%.2f times", player.preferences.sleepPitchFactor)).monospacedDigit()
            PlayerSlider(value: Binding(get: { Double(player.preferences.sleepPitchFactor) }, set: { value in updatePlayer(player) { $0.sleepPitchFactor = Float(value) } }), in: 0.85...1)
                .accessibilityLabel("Sleep Pitch").accessibilityValue(String(format: "%.2f times", player.preferences.sleepPitchFactor))
        }
    }
}
struct PlayerPreferencesPanel: View {
    @Bindable var player: PlaybackService
    let onClose: () -> Void
    let onTimeDisplay: () -> Void
    var body: some View { ListeningSettingsSheet(title: "Player Settings", onClose: onClose) {
        PlaybackPreferenceSections(player: player, onTimeDisplay: onTimeDisplay)
    } }
}
struct PlaybackPreferencesView: View {
    @Bindable var player: PlaybackService
    var body: some View { ListenerFlow { PlaybackPreferenceSections(player: player) }.navigationTitle("Playback") }
}
private struct PlaybackPreferenceSections: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var player: PlaybackService
    var onTimeDisplay: (() -> Void)? = nil
    private func binding(_ get: @escaping () -> Bool, _ change: @escaping (inout PlaybackPreferences, Bool) -> Void) -> Binding<Bool> {
        Binding(get: get, set: { value in updatePlayer(player) { change(&$0, value) } })
    }
    var body: some View {
        Section("Display") {
            if let onTimeDisplay {
                Button("Time Display", systemImage: "clock", action: onTimeDisplay).frame(minHeight: 44)
            } else {
                NavigationLink {
                    ListenerFlow { PlayerTimeControls(player: player) }.navigationTitle("Time Display").navigationBarTitleDisplayMode(.inline)
                } label: { Label("Time Display", systemImage: "clock") }
            }
            PlayerTitleAndAuthorToggle(player: player)
        }
        Section("Skip Buttons") {
            numberPicker("Back", value: player.preferences.backwardSeconds, choices: [5,10,15,20,30,45,60]) { value in updatePlayer(player) { $0.backwardSeconds = value } }
            numberPicker("Forward", value: player.preferences.forwardSeconds, choices: [5,10,15,20,30,45,60]) { value in updatePlayer(player) { $0.forwardSeconds = value } }
        }
        Section {
            Toggle("Automatic Rewind", isOn: binding({ player.preferences.resumeRewindEnabled }, { $0.resumeRewindEnabled = $1 }))
            if player.preferences.resumeRewindEnabled {
                numberPicker("Maximum Rewind", value: player.preferences.resumeRewindMaxSeconds, choices: Array(0...60)) { value in updatePlayer(player) { $0.resumeRewindMaxSeconds = value } }
                Picker("Reach Maximum After", selection: Binding(get: { player.preferences.resumeRewindMaxPauseMinutes },
                    set: { value in updatePlayer(player) { $0.resumeRewindMaxPauseMinutes = value } })) {
                    ForEach(Array(stride(from: 15, through: 720, by: 15)), id: \.self) { minutes in
                        Text(PlayerTimePresentation.length(Double(minutes * 60))).tag(minutes)
                    }
                }
            }
        } header: { Text("Rewind After a Pause") } footer: {
            if player.preferences.resumeRewindEnabled && player.preferences.resumeRewindMaxSeconds > 0 {
                Text("\(rewindPreview) Seeking while paused keeps your chosen position.")
            } else { Text("Playback resumes where you paused.") }
        }
        Section("Sleep Timer") {
            numberPicker("Default Timer", value: player.preferences.sleepMinutes, choices: PlayerSettingChoices.sleepMinutes, unit: "minutes") { value in updatePlayer(player) { $0.sleepMinutes = value } }
            numberPicker("Fade Out", value: player.preferences.sleepFadeSeconds, choices: PlayerSettingChoices.fades) { value in updatePlayer(player) { $0.sleepFadeSeconds = value } }
            Toggle("Motion Snooze", isOn: binding({ player.preferences.shakeSnooze }, { $0.shakeSnooze = $1 }))
            Toggle("Snooze Sound", isOn: binding({ player.preferences.sleepSnoozeSound }, { $0.sleepSnoozeSound = $1 }))
            if player.isCasting && player.preferences.sleepSnoozeSound {
                Text("Snooze Sound is unavailable while casting.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
        }
        Section {
            Toggle("Automatic Sleep Timer", isOn: binding({ player.preferences.autoSleep }, { $0.autoSleep = $1 }))
            if player.preferences.autoSleep {
                Toggle("Only While Charging", isOn: binding({ player.preferences.autoSleepOnlyWhileCharging }, { $0.autoSleepOnlyWhileCharging = $1 }))
                Picker("Night Starts At", selection: Binding(get: { player.preferences.sleepHour }, set: { value in updatePlayer(player) { $0.sleepHour = value } })) {
                    ForEach(Array(Set(Array(18...23) + [player.preferences.sleepHour])).sorted(), id: \.self) {
                        Text(String(format: "%02d:00", $0)).tag($0)
                    }
                }
                Toggle("Use Black Theme at Night", isOn: binding({ player.preferences.nighttimeBlackTheme }, { $0.nighttimeBlackTheme = $1 }))
            }
        } header: { Text("Night Listening") } footer: {
            Text(player.preferences.autoSleep && player.preferences.autoSleepOnlyWhileCharging
                 ? "Start a timer with Sleep Mode when listening on power at night until 06:00. Unplugging keeps the timer running."
                 : "Start a timer when listening between your chosen hour and 06:00.")
        }
        SleepModeControls(player: player)
    }
    private var rewindPreview: String {
        let p = player.preferences
        let minutes = min(15, p.resumeRewindMaxPauseMinutes / 3)
        let seconds = PlaybackTimeline.rewindSeconds(pauseSeconds: Double(minutes * 60), enabled: true,
            maximum: p.resumeRewindMaxSeconds, maxPauseMinutes: p.resumeRewindMaxPauseMinutes)
        return "A \(minutes)-minute pause rewinds \(Int(seconds)) s."
    }
    private func numberPicker(_ title: String, value: Int, choices: [Int], unit: String = "seconds", change: @escaping (Int) -> Void) -> some View {
        Picker(title, selection: Binding(get: { value }, set: change)) {
            ForEach(Array(Set(choices + [value])).sorted(), id: \.self) { choice in
                Text(choice == 0 ? "Off" : "\(choice) \(choice == 1 ? String(unit.dropLast()) : unit)").tag(choice)
            }
        }
    }
}
struct PlayerTimesPanel: View {
    @Bindable var player: PlaybackService
    let onClose: () -> Void
    var body: some View {
        ListeningSettingsSheet(title: "Time Display", onClose: onClose) {
            PlayerTimeControls(player: player)
        }
    }
}
private struct PlayerTimeControls: View {
    @Bindable var player: PlaybackService
    var body: some View {
            Picker("Timeline", selection: Binding(get: { player.preferences.timeMode }, set: { value in updatePlayer(player) { $0.timeMode = value } })) {
                Text("Chapter").tag("chapter")
                Text("File").tag("file")
                Text("Book").tag("book")
            }
            timePicker("Left", kind: player.preferences.leftTime) { value in updatePlayer(player) { $0.leftTime = value } }
            timePicker("Middle", kind: player.preferences.middleTime) { value in updatePlayer(player) { $0.middleTime = value } }
            timePicker("Right", kind: player.preferences.rightTime) { value in updatePlayer(player) { $0.rightTime = value } }
            Toggle("Use Listening Time", isOn: Binding(get: { player.preferences.adjustTimeForRate }, set: { value in updatePlayer(player) { $0.adjustTimeForRate = value } }))
            Section { Button("Restore Defaults") { updatePlayer(player) { $0.leftTime = .chapterElapsed; $0.middleTime = .bookRemaining; $0.rightTime = .chapterDuration; $0.adjustTimeForRate = false } }.frame(minHeight: 44) } footer: { Text("Listening time adjusts remaining time for playback speed.") }
    }
    private func timePicker(_ title: String, kind: PlayerTimeDisplay, change: @escaping (PlayerTimeDisplay) -> Void) -> some View {
        Picker(title, selection: Binding(get: { kind }, set: change)) { ForEach(PlayerTimeDisplay.allCases) { Text($0.label.capitalized).tag($0) } }
    }
}
struct EqualizerPanel: View {
    @Environment(\.listenerPalette) private var palette
    @State private var moreBands = false
    @Bindable var player: PlaybackService
    let onClose: () -> Void
    var body: some View {
        ListeningSettingsSheet(title: "Sound", onClose: onClose) {
            Section {
                Toggle("Enable Equalizer", isOn: Binding(get: { player.eqEnabled }, set: { player.setEQEnabled($0) }))
                Button("Reset Sound Settings") { player.setPitch(0); player.setBalance(0); player.setLoudness(0); player.setEQ(gains: Array(repeating: 0, count: 5)); player.setEQEnabled(false) }.foregroundStyle(palette.primary).frame(minHeight: 44)
                if player.preferences.rememberOutputEQ { Text("Sound settings for \(player.outputName)").font(.subheadline).foregroundStyle(palette.onSurfaceVariant) }
            }
            band(0, title: "Bass")
            band(4, title: "Treble")
            Section {
                DisclosureGroup("More Bands", isExpanded: $moreBands) {
                    ForEach(1...3, id: \.self) { index in bandControl(index, title: EqualizerResponse.labels[index]) }
                }
            }
            Section {
                Picker("Loudness", selection: Binding(get: { player.preferences.loudnessLevel }, set: { player.setLoudness($0) })) {
                    Text("Off").tag(0)
                    ForEach(1...5, id: \.self) { Text("Level \($0)").tag($0) }
                }.accessibilityIdentifier("speaker-loudness")
            } header: { Text("Local playback") } footer: {
                Text(player.preferences.loudnessLevel == 0 ? "Boost quiet audio on speakers, headphones and connected audio devices." :
                    player.loudnessAvailable ? "Loudness is active on this output." : "Loudness is saved but unavailable on this output.")
            }
            Section("Pitch") {
                Text(String(format: "%+.1f semitones", player.pitchSemitones)).monospacedDigit()
                PlayerSlider(value: Binding(get: { Double(player.pitchSemitones) }, set: { player.setPitch(Float($0)) }), in: -6...6, step: 0.5)
                    .accessibilityLabel("Pitch").accessibilityValue(String(format: "%+.1f semitones", player.pitchSemitones))
                if player.sleepModeActive { Text("Sleep mode also applies its pitch setting.").font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
            }
            Section("Balance") {
                Text(balanceLabel)
                PlayerSlider(value: Binding(get: { Double(player.balance) }, set: { player.setBalance(Float($0)) }), in: -1...1, step: 0.05)
                    .accessibilityLabel("Balance").accessibilityValue(balanceLabel)
            }
            Section {
                Toggle("Remember Sound per Output", isOn: Binding(get: { player.preferences.rememberOutputEQ }, set: { value in updatePlayer(player) { $0.rememberOutputEQ = value } }))
            } footer: {
                Text("Save equalizer, pitch and balance for each output. Loudness stays the same across supported outputs.")
            }
        }
    }
    private func band(_ index: Int, title: String) -> some View {
        Section(title) { bandControl(index, title: title, showTitle: false) }
    }
    private func bandControl(_ index: Int, title: String, showTitle: Bool = true) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack { if showTitle { Text(title); Spacer() }; Text(String(format: "%+.1f dB", player.eqGains[index])).monospacedDigit() }
            PlayerSlider(value: Binding(get: { Double(player.eqGains[index]) }, set: { value in var gains = player.eqGains; gains[index] = Float(value); player.setEQ(gains: gains) }), in: -12...12, step: 0.5)
                .accessibilityLabel("\(title) Level").accessibilityValue(String(format: "%+.1f decibels", player.eqGains[index]))
        }.padding(.vertical, 4)
    }
    private var balanceLabel: String { abs(player.balance) < 0.01 ? "Centered" : "\(player.balance < 0 ? "Left" : "Right") \(Int((abs(player.balance) * 100).rounded())) percent" }
}
