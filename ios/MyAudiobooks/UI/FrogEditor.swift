import SwiftUI
import UIKit

private extension FrogAvatar {
    var description: String {
        FrogPart.allCases.map { self[$0] }
            .filter { $0 != .nohat && $0 != .noglasses && $0 != .noneck }
            .map(\.label).joined(separator: ", ")
    }
}

struct FrogProfileRow: View {
    let activity: ListeningActivityStore
    @State private var editing = false
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        let avatar = activity.frogRewards.avatar
        Button { editing = true } label: {
            HStack(spacing: 12) {
                FrogPortraitView(look: avatar).frame(width: 56, height: 48)
                Text("Customize frog").foregroundStyle(.primary)
                Spacer()
                Image(systemName: "pencil").foregroundStyle(palette.primary)
            }.contentShape(Rectangle())
        }
        .accessibilityLabel("Customize frog")
        .accessibilityValue(avatar.description)
        .accessibilityIdentifier("frog-edit")
        .sheet(isPresented: $editing) {
            NavigationStack {
                FrogEditor(activity: activity, initial: avatar)
            }
            .presentationDetents([.large])
            .presentationDragIndicator(.visible)
            .tint(palette.primary)
        }
    }
}

private struct FrogEditor: View {
    let activity: ListeningActivityStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.listenerPalette) private var palette
    @State private var draft: FrogAvatar
    @State private var part: FrogPart = .type
    @State private var preview: FrogChoice?
    @State private var achievements = false
    @State private var today = ListeningDay(Date())

    init(activity: ListeningActivityStore, initial: FrogAvatar) {
        self.activity = activity
        _draft = State(initialValue: initial)
    }

    private var rewards: FrogRewards { activity.frogRewards }
    private var displayed: FrogAvatar { preview.map { draft.selecting($0) } ?? draft }
    private var status: String? {
        if activity.unreadableLedger || activity.errorMessage != nil { return "Listening progress unavailable" }
        return activity.enabled ? nil : "Listening activity is paused"
    }

    var body: some View {
        // Read the lock state with the editor content, even while the navigation
        // bar is returning from Achievements and its buttons are being reused.
        let canSave = preview == nil && draft.isAvailable(rewards.earned)
        GeometryReader { geometry in
            let size = geometry.size
            if size.width >= 550 && size.width > size.height {
                HStack(spacing: 0) {
                    stage(width: size.width * 0.42, height: size.height)
                    choices
                }
            } else {
                VStack(spacing: 0) {
                    stage(width: size.width, height: max(156, min(350, size.height * 0.45)))
                    choices
                }
            }
        }
        .background(palette.background)
        .navigationTitle("Your frog")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }.accessibilityIdentifier("frog-cancel")
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    guard preview == nil, rewards.save(draft) else { return }
                    dismiss()
                } label: {
                    HStack(spacing: 5) {
                        if !canSave { Image(systemName: "lock.fill").font(.caption) }
                        Text("Save").fontWeight(.semibold)
                    }
                }
                .buttonStyle(.borderedProminent)
                .tint(canSave ? palette.primary : palette.onSurfaceVariant)
                .foregroundStyle(palette.onPrimary)
                .accessibilityLabel("Save")
                .accessibilityHint(canSave ? "Saves your frog." : "Stop previewing the locked item to save.")
                .accessibilityIdentifier("frog-save")
                .disabled(!canSave)
                .id(canSave)
            }
        }
        .navigationDestination(isPresented: $achievements) {
            FrogAchievementsView(rewards: rewards, draft: draft, status: status, onChoose: choose)
        }
        .onAppear { refreshDay() }
        .onChange(of: scenePhase) { _, phase in if phase == .active { refreshDay() } }
        .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged)) { _ in refreshDay() }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.significantTimeChangeNotification)) { _ in refreshDay() }
        .onChange(of: rewards.earned) { _, earned in
            if let preview, preview.available(earned) { choose(preview) }
        }
    }

    private func refreshDay() { today = ListeningDay(Date(), in: .current) }

    private func choose(_ choice: FrogChoice) {
        part = choice.part
        if choice.available(rewards.earned) {
            draft = draft.selecting(choice)
            preview = nil
        } else {
            preview = choice
        }
        achievements = false
    }

    private func stage(width: CGFloat, height: CGFloat) -> some View {
        let showRecord = width >= 346 && height >= 300 && status == nil && rewards.progress.bestRun > 0
        return FrogStage(look: displayed, streak: rewards.progress.streak(today: today), status: status,
                         record: showRecord ? rewards.progress.recordText(earned: rewards.earned) : nil,
                         compact: width < 310,
                         randomize: { draft = draft.randomized(earned: rewards.earned); preview = nil },
                         reset: { draft = .original; preview = nil }, showAchievements: { achievements = true })
            .frame(width: width, height: height)
    }

    private var choices: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                ForEach(FrogPart.allCases, id: \.self) { option in
                    let selected = part == option
                    Button { part = option; preview = nil } label: {
                        Text(option == .neckwear ? "Neck" : option.label)
                            .font(.caption.weight(selected ? .bold : .medium))
                            .foregroundStyle(selected ? palette.primary : palette.onSurfaceVariant)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .contentShape(Rectangle())
                            .overlay(alignment: .bottom) {
                                if selected { Capsule().fill(palette.primary).frame(width: 34, height: 3) }
                            }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(option.label)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                    .accessibilityIdentifier("frog-part-" + String(describing: option))
                }
            }
            Divider()
            if let preview, let reward = preview.reward, !preview.available(rewards.earned) {
                FrogLockNotice(choice: preview, reward: reward, progress: rewards.progress, status: status) {
                    self.preview = nil
                }
            }
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 84), spacing: 8, alignment: .top)], spacing: 8) {
                        ForEach(part.choices, id: \.self) { choice in
                            FrogOptionView(choice: choice, draft: draft, selected: choice == displayed[part],
                                           available: choice.available(rewards.earned)) { choose(choice) }
                                .id(choice)
                        }
                    }.padding(.horizontal, 16).padding(.vertical, 12)
                }
                .accessibilityIdentifier("frog-options")
                .id(part)
                .onAppear { proxy.scrollTo(displayed[part], anchor: .center) }
            }
        }
    }
}

private struct FrogStage: View {
    let look: FrogAvatar
    let streak: FrogStreak
    let status: String?
    let record: String?
    let compact: Bool
    let randomize: () -> Void
    let reset: () -> Void
    let showAchievements: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        VStack(spacing: 0) {
            ZStack {
                FrogPortraitView(look: look, onLily: true)
                    .phaseAnimator([false, true], trigger: look) { content, lifted in
                        content.offset(y: lifted && !reduceMotion ? -6 : 0)
                    } animation: { _ in .easeInOut(duration: 0.11) }
            }
            .padding(.top, 8)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Frog preview")
            .accessibilityValue(look.description)
            .accessibilityIdentifier("frog-preview")
            HStack(spacing: 24) {
                Button(action: randomize) {
                    Label("Randomize", systemImage: "shuffle").frame(minHeight: 44)
                }.accessibilityIdentifier("frog-randomize")
                Button(action: reset) { Text("Reset").frame(minWidth: 44, minHeight: 44) }
                    .accessibilityIdentifier("frog-reset")
            }
            .font(.subheadline.weight(.medium))
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    if let status { Text(status).font(.caption) }
                    else {
                        Text(streak.days == 0 ? "Listening streak" : "\(streak.days)-day streak")
                            .font(.subheadline.weight(.semibold))
                        Text(streak.todayMet ? "Today’s minute counted" : "1 min counts today")
                            .font(.caption).foregroundStyle(palette.onSurfaceVariant)
                    }
                }.accessibilityElement(children: .combine).accessibilityIdentifier("frog-streak")
                Spacer(minLength: 0)
                Button(action: showAchievements) {
                    if compact {
                        Label("Achievements", systemImage: "trophy").labelStyle(.iconOnly).frame(width: 44, height: 44)
                    } else {
                        Label("Achievements", systemImage: "trophy").font(.subheadline.weight(.medium)).frame(minHeight: 44)
                    }
                }.accessibilityIdentifier("frog-achievements")
            }
            .padding(.horizontal, 16).frame(minHeight: 54)
            if let record {
                Text(record).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 16).padding(.bottom, 8)
            }
        }
    }
}

private struct FrogOptionView: View {
    let choice: FrogChoice
    let draft: FrogAvatar
    let selected: Bool
    let available: Bool
    let action: () -> Void
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
        Button(action: action) {
            VStack(spacing: 4) {
                if choice.part == .color {
                    let paint = FrogPaint(choice)
                    ZStack {
                        Circle().fill(paint.shadow).frame(width: 44, height: 44)
                        Circle().fill(paint.skin).frame(width: 41, height: 41).offset(y: -1.5)
                        Circle().stroke(palette.onSurface.opacity(0.35), lineWidth: 1).frame(width: 44, height: 44)
                    }.frame(width: 52, height: 52)
                } else {
                    FrogPortraitView(look: draft.selecting(choice)).frame(width: 72, height: 56)
                }
                Text(choice.label).font(.caption.weight(.medium)).multilineTextAlignment(.center)
                    .foregroundStyle(selected ? palette.onPrimaryContainer : palette.onSurface)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.horizontal, 3).padding(.vertical, 8)
            .frame(maxWidth: .infinity)
            .background(selected ? palette.primaryContainer : Color.clear, in: shape)
            .overlay { if selected { shape.strokeBorder(palette.primary, lineWidth: 2) } }
            .overlay(alignment: .topTrailing) {
                if !available || selected {
                    Image(systemName: available ? "checkmark.circle.fill" : "lock.fill")
                        .font(.caption).foregroundStyle(selected ? palette.primary : palette.onSurfaceVariant)
                        .padding(5)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(choice.label)
        .accessibilityValue(!available ? "Locked" : choice.reward != nil ? "Earned" : "")
        .accessibilityHint(available ? "" : "Preview and see how to earn this item")
        .accessibilityAddTraits(selected ? [.isSelected, .isButton] : .isButton)
        .accessibilityIdentifier("frog-choice-" + choice.rawValue)
    }
}
