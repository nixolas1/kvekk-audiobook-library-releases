import SwiftUI

@MainActor private func updatePlayer(_ player: PlaybackService, _ change: (inout PlaybackPreferences) -> Void) {
    var value = player.preferences; change(&value); player.applyPreferences(value)
}
private struct ListeningSettingsSheet<Content: View>: View {
    let title: String
    let onClose: () -> Void
    @ViewBuilder let content: () -> Content
    var body: some View {
        NavigationStack {
            Form(content: content).navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close", systemImage: "xmark", action: onClose).labelStyle(.iconOnly) } }
        }.presentationDragIndicator(.visible)
    }
}
struct PlaybackSpeedPanel: View {
    @Bindable var player: PlaybackService
    let onClose: () -> Void
    let onSleep: () -> Void
    @State private var draft = 1.0
    @State private var editingSpeed = false
    var body: some View {
        ListeningSettingsSheet(title: "Playback Speed", onClose: onClose) {
            Section {
                LabeledContent("Speed", value: PlayerTimePresentation.speedLabel(draft))
                PlayerSlider(value: $draft, in: 0.5...3, step: 0.05, onEditingChanged: { editing in editingSpeed = editing; if !editing { player.setRate(Float(draft)) } })
                    .accessibilityLabel("Playback Speed").accessibilityValue(PlayerTimePresentation.speedLabel(draft))
            }.disabled(player.sleepModeActive)
            Section("Presets") {
                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 8) {
                    ForEach(PlayerSettingChoices.speeds, id: \.self) { speed in
                        Button { player.setRate(Float(speed)); draft = speed } label: {
                            HStack(spacing: 8) {
                                Text(PlayerTimePresentation.speedLabel(speed))
                                if abs(Double(player.rate) - speed) < 0.01 { Image(systemName: "checkmark") }
                            }.frame(maxWidth: .infinity, minHeight: 44).contentShape(Rectangle())
                        }.buttonStyle(.bordered).disabled(player.sleepModeActive)
                            .accessibilityAddTraits(abs(Double(player.rate) - speed) < 0.01 ? .isSelected : [])
                    }
                }.padding(.vertical, 4)
            }
            if player.sleepModeActive { Section { Text("Sleep mode controls the pace while the timer is running."); Button("Open Sleep Settings", action: onSleep).frame(minHeight: 44) } }
        }.onAppear { draft = Double(player.rate) }.onChange(of: player.rate) { _, value in draft = Double(value) }
            .onChange(of: draft) { _, value in if !editingSpeed && abs(Float(value) - player.rate) > 0.0001 { player.setRate(Float(value)) } }
    }
}
struct SleepTimerPanel: View {
    @Bindable var player: PlaybackService
    let onClose: () -> Void
    let onMode: () -> Void
    @State private var minutes = 30
    var body: some View {
        ListeningSettingsSheet(title: "Sleep Timer", onClose: onClose) {
            if let remaining = player.sleepRemainingSeconds {
                Section("Current Timer") {
                    LabeledContent("Stops In", value: clockLabel(Double(remaining)))
                    Button("Snooze") { snooze() }.frame(minHeight: 44)
                    Button("Cancel Timer") { player.setSleep(minutes: nil) }.frame(minHeight: 44)
                }
            } else if player.sleepExpired { Section { Text("Sleep timer finished."); Button("Snooze") { snooze() }.frame(minHeight: 44) } }
            Section {
                Picker("Stop Playing After", selection: $minutes) { ForEach(PlayerSettingChoices.sleepMinutes, id: \.self) { Text("\($0) minutes").tag($0) } }
                Button(player.sleepRemainingSeconds == nil ? "Start Timer" : "Update Timer") { updatePlayer(player) { $0.sleepMinutes = minutes }; player.setSleep(minutes: minutes) }.frame(minHeight: 44)
            }
            Section {
                Toggle("Sleep Mode", isOn: Binding(get: { player.preferences.sleepModeEnabled }, set: { value in updatePlayer(player) { $0.sleepModeEnabled = value } }))
                Button("Sleep Mode Settings", systemImage: "slider.horizontal.3", action: onMode).frame(minHeight: 44)
            } footer: { Text("Use a separate speed and pitch while a sleep timer runs. Normal settings return afterwards.") }
        }.onAppear { minutes = PlayerSettingChoices.sleepMinutes[PlayerSettingChoices.nearestIndex(player.preferences.sleepMinutes, in: PlayerSettingChoices.sleepMinutes)] }
    }
    private func snooze() { if player.canSnooze { player.snoozeSleep() } else { player.setSleep(minutes: player.preferences.sleepMinutes) } }
}
struct SleepModePanel: View {
    @Bindable var player: PlaybackService
    let onClose: () -> Void
    var body: some View { ListeningSettingsSheet(title: "Sleep Mode", onClose: onClose) { SleepModeControls(player: player) } }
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
        Section { Button("Time Display", systemImage: "clock", action: onTimeDisplay).frame(minHeight: 44) }
        PlaybackPreferenceSections(player: player)
    } }
}
struct PlaybackPreferencesView: View {
    @Bindable var player: PlaybackService
    var body: some View { Form { PlaybackPreferenceSections(player: player) }.navigationTitle("Playback") }
}
private struct PlaybackPreferenceSections: View {
    @Bindable var player: PlaybackService
    private func binding(_ get: @escaping () -> Bool, _ change: @escaping (inout PlaybackPreferences, Bool) -> Void) -> Binding<Bool> {
        Binding(get: get, set: { value in updatePlayer(player) { change(&$0, value) } })
    }
    var body: some View {
        Section("Skip Buttons") {
            numberPicker("Back", value: player.preferences.backwardSeconds, choices: [5,10,15,20,30,45,60]) { value in updatePlayer(player) { $0.backwardSeconds = value } }
            numberPicker("Forward", value: player.preferences.forwardSeconds, choices: [5,10,15,20,30,45,60]) { value in updatePlayer(player) { $0.forwardSeconds = value } }
        }
        Section {
            Toggle("Automatic Rewind", isOn: binding({ player.preferences.resumeRewindEnabled }, { $0.resumeRewindEnabled = $1 }))
            if player.preferences.resumeRewindEnabled { numberPicker("Maximum Rewind", value: player.preferences.resumeRewindMaxSeconds, choices: [5,10,15,20,30,45,60]) { value in updatePlayer(player) { $0.resumeRewindMaxSeconds = value } } }
        } header: { Text("Rewind After a Pause") } footer: { Text("Longer pauses rewind farther, up to the maximum after 24 hours. Seeking while paused keeps your chosen position.") }
        Section("Sleep Timer") {
            numberPicker("Default Timer", value: player.preferences.sleepMinutes, choices: PlayerSettingChoices.sleepMinutes, unit: "minutes") { value in updatePlayer(player) { $0.sleepMinutes = value } }
            numberPicker("Fade Out", value: player.preferences.sleepFadeSeconds, choices: PlayerSettingChoices.fades) { value in updatePlayer(player) { $0.sleepFadeSeconds = value } }
            Toggle("Motion Snooze", isOn: binding({ player.preferences.shakeSnooze }, { $0.shakeSnooze = $1 }))
            Toggle("Snooze Sound", isOn: binding({ player.preferences.sleepSnoozeSound }, { $0.sleepSnoozeSound = $1 }))
        }
        Section {
            Toggle("Automatic Sleep Timer", isOn: binding({ player.preferences.autoSleep }, { $0.autoSleep = $1 }))
            if player.preferences.autoSleep {
                Picker("Night Starts At", selection: Binding(get: { player.preferences.sleepHour }, set: { value in updatePlayer(player) { $0.sleepHour = value } })) {
                    ForEach(18...23, id: \.self) { Text("\($0):00").tag($0) }
                }
            }
        } header: { Text("Night Listening") } footer: { Text("Start a sleep timer when listening at night. Appearance follows your device settings.") }
        SleepModeControls(player: player)
    }
    private func numberPicker(_ title: String, value: Int, choices: [Int], unit: String = "seconds", change: @escaping (Int) -> Void) -> some View {
        Picker(title, selection: Binding(get: { value }, set: change)) {
            ForEach(Array(Set(choices + [value])).sorted(), id: \.self) { choice in Text(choice == 0 ? "Off" : "\(choice) \(unit)").tag(choice) }
        }
    }
}
struct PlayerTimesPanel: View {
    @Bindable var player: PlaybackService
    let onClose: () -> Void
    var body: some View {
        ListeningSettingsSheet(title: "Time Display", onClose: onClose) {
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
    }
    private func timePicker(_ title: String, kind: PlayerTimeDisplay, change: @escaping (PlayerTimeDisplay) -> Void) -> some View {
        Picker(title, selection: Binding(get: { kind }, set: change)) { ForEach(PlayerTimeDisplay.allCases) { Text($0.label.capitalized).tag($0) } }
    }
}
struct EqualizerPanel: View {
    @State private var moreBands = false
    @Bindable var player: PlaybackService
    let onClose: () -> Void
    var body: some View {
        ListeningSettingsSheet(title: "Sound", onClose: onClose) {
            Section {
                Toggle("Enable Equalizer", isOn: Binding(get: { player.eqEnabled }, set: { player.setEQEnabled($0) }))
                Button("Reset Sound Settings") { player.setPitch(0); player.setBalance(0); player.setLoudness(0); player.setEQ(gains: Array(repeating: 0, count: 5)); player.setEQEnabled(false) }.frame(minHeight: 44)
                if player.preferences.rememberOutputEQ { Text("Equalizer for \(player.outputName)").font(.subheadline).foregroundStyle(.secondary) }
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
            } header: { Text("Built-in Speaker") } footer: {
                Text(player.preferences.loudnessLevel == 0 ? "Boost quiet audio on the built-in speaker." :
                    player.loudnessOnBuiltInSpeaker ? "Active on the built-in speaker." : "Saved for the built-in speaker. Inactive on this output.")
            }
            Section("Pitch") {
                Text(String(format: "%+.1f semitones", player.pitchSemitones)).monospacedDigit()
                PlayerSlider(value: Binding(get: { Double(player.pitchSemitones) }, set: { player.setPitch(Float($0)) }), in: -6...6, step: 0.5)
                    .accessibilityLabel("Pitch").accessibilityValue(String(format: "%+.1f semitones", player.pitchSemitones))
                if player.sleepModeActive { Text("Sleep mode also applies its pitch setting.").font(.footnote).foregroundStyle(.secondary) }
            }
            Section("Balance") {
                Text(balanceLabel)
                PlayerSlider(value: Binding(get: { Double(player.balance) }, set: { player.setBalance(Float($0)) }), in: -1...1, step: 0.1)
                    .accessibilityLabel("Balance").accessibilityValue(balanceLabel)
            }
            Section { Toggle("Remember Equalizer per Output", isOn: Binding(get: { player.preferences.rememberOutputEQ }, set: { value in updatePlayer(player) { $0.rememberOutputEQ = value } })) } footer: { Text("Automatically switch saved equalizer settings when the audio output changes. Pitch and balance apply to all outputs.") }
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
