import SwiftUI

extension FrogProgress {
    func recordText(earned: Set<FrogReward>) -> String {
        let record = "Best streak \(bestRun) " + (bestRun == 1 ? "day" : "days")
        guard let next = nextStreak(earned: earned) else { return record }
        return record + " · Next reward at \(next.goal.target) days"
    }
}

private extension FrogReward {
    var requirement: String {
        switch goal {
        case .streak(let days): return "Listen for 1 min a day, \(days) days in a row"
        case .minutes(let minutes):
            return minutes < 60 ? "Listen for \(minutes) minutes" : "Listen for \(minutes / 60) hours"
        case .books(1): return "Finish a book by listening"
        case .books(let count): return "Finish \(count) different books by listening"
        case .list: return "Create a custom list in Library"
        case .bookmark: return "Save a bookmark in the player"
        case .source: return "Turn on a catalog such as LibriVox or Audible in Sources"
        }
    }

    func progressText(_ progress: FrogProgress, status: String?) -> String? {
        switch goal {
        case .streak(let target): return status ?? "Best \(progress.bestRun) of \(target) days"
        case .minutes(let target): return status ?? "\(progress.minutes) of \(target) min"
        case .books(1): return status ?? "\(progress.books) of 1 book"
        case .books(let target): return status ?? "\(progress.books) of \(target) books"
        default: return nil
        }
    }
}

struct FrogLockNotice: View {
    let choice: FrogChoice
    let reward: FrogReward
    let progress: FrogProgress
    let status: String?
    let close: () -> Void
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "lock.fill").font(.footnote).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text([choice.label, reward.progressText(progress, status: status)].compactMap { $0 }.joined(separator: " · "))
                    .font(.footnote.weight(.semibold))
                Text(reward.requirement).font(.caption).foregroundStyle(palette.onSurfaceVariant)
            }
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("frog-locked")
            Spacer(minLength: 0)
            Button(action: close) {
                Image(systemName: "xmark").frame(width: 44, height: 44)
            }
            .accessibilityLabel("Stop previewing")
            .accessibilityIdentifier("frog-stop-preview")
        }
        .padding(.leading, 16).padding(.trailing, 4).padding(.vertical, 6)
        .background(palette.surfaceContainer)
    }
}

struct FrogAchievementsView: View {
    let rewards: FrogRewards
    let draft: FrogAvatar
    let status: String?
    let onChoose: (FrogChoice) -> Void
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        List {
            VStack(alignment: .leading, spacing: 6) {
                Text("\(rewards.earned.count) of \(FrogReward.allCases.count) earned").font(.headline)
                Text(status ?? rewards.progress.recordText(earned: rewards.earned)).font(.subheadline)
                Text("One minute of listening in a day counts toward a streak. Earned items are yours to keep.")
                    .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }.padding(.vertical, 8).listRowBackground(Color.clear)
            ForEach(FrogReward.allCases, id: \.self) { reward in
                if let choice = FrogChoice.allCases.first(where: { $0.reward == reward }) {
                    rewardRow(choice, reward: reward).listRowBackground(Color.clear)
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(palette.background)
        .navigationTitle("Achievements")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func rewardRow(_ choice: FrogChoice, reward: FrogReward) -> some View {
        let unlocked = rewards.earned.contains(reward)
        return Button { onChoose(choice) } label: {
            HStack(spacing: 12) {
                FrogPortraitView(look: draft.selecting(choice)).frame(width: 56, height: 48)
                VStack(alignment: .leading, spacing: 4) {
                    Text(choice.label).font(.subheadline.weight(.semibold))
                    Text(reward.requirement).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                    if unlocked {
                        Text("Earned").font(.caption.weight(.medium)).foregroundStyle(palette.primary)
                    } else if let detail = reward.progressText(rewards.progress, status: status) {
                        Text(detail).font(.caption.weight(.medium)).foregroundStyle(palette.onSurfaceVariant)
                        if status == nil {
                            ProgressView(value: Double(min(reward.goal.target, rewards.progress.amount(reward))),
                                         total: Double(reward.goal.target)).accessibilityHidden(true)
                        }
                    }
                }
                Spacer(minLength: 0)
                Image(systemName: unlocked ? "checkmark.circle.fill" : "lock.fill")
                    .foregroundStyle(unlocked ? palette.primary : palette.onSurfaceVariant)
                    .accessibilityHidden(true)
            }.padding(.vertical, 6).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityValue(unlocked ? "Earned" : "Locked")
        .accessibilityHint(unlocked ? "Try on this item" : "Preview this item")
        .accessibilityIdentifier("frog-reward-" + choice.rawValue)
    }
}
