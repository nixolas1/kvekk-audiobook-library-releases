import Foundation

enum FrogPart: Int, CaseIterable {
    case type, color, mood, hat, glasses, neckwear
    var label: String {
        switch self {
        case .type: return "Type"
        case .color: return "Color"
        case .mood: return "Mood"
        case .hat: return "Hats"
        case .glasses: return "Glasses"
        case .neckwear: return "Neckwear"
        }
    }
    var choices: [FrogChoice] { FrogChoice.allCases.filter { $0.part == self } }
}

enum FrogChoice: String, CaseIterable {
    case pond, speckled, tree, tiger, horned, starry
    case leaf, mint, sky, peach, lilac, honey, coral, cocoa, lagoon, rose, blueberry, moonlight
    case happy, grin, sleepy, wink, curious, grumpy, surprise, love, cheeky
    case nohat, sprout, daisy, beanie, headphones, cap, ribbon, straw, mushroom, beret, wizard, crown
    case noglasses, round, square, hearts, goggles, monocle
    case noneck, bowtie, scarf, bell, pearls, bandana

    var part: FrogPart {
        switch self {
        case .pond, .speckled, .tree, .tiger, .horned, .starry: return .type
        case .leaf, .mint, .sky, .peach, .lilac, .honey, .coral, .cocoa, .lagoon, .rose, .blueberry, .moonlight: return .color
        case .happy, .grin, .sleepy, .wink, .curious, .grumpy, .surprise, .love, .cheeky: return .mood
        case .nohat, .sprout, .daisy, .beanie, .headphones, .cap, .ribbon, .straw, .mushroom, .beret, .wizard, .crown: return .hat
        case .noglasses, .round, .square, .hearts, .goggles, .monocle: return .glasses
        case .noneck, .bowtie, .scarf, .bell, .pearls, .bandana: return .neckwear
        }
    }

    var label: String {
        switch self {
        case .pond: return "Pond"
        case .speckled: return "Speckled"
        case .tree: return "Tree"
        case .tiger: return "Tiger"
        case .horned: return "Horned"
        case .starry: return "Starry"
        case .leaf: return "Leaf"
        case .mint: return "Mint"
        case .sky: return "Sky"
        case .peach: return "Peach"
        case .lilac: return "Lilac"
        case .honey: return "Honey"
        case .coral: return "Coral"
        case .cocoa: return "Cocoa"
        case .lagoon: return "Lagoon"
        case .rose: return "Rose"
        case .blueberry: return "Blueberry"
        case .moonlight: return "Moonlight"
        case .happy: return "Happy"
        case .grin: return "Grinning"
        case .sleepy: return "Sleepy"
        case .wink: return "Winking"
        case .curious: return "Curious"
        case .grumpy: return "Grumpy"
        case .surprise: return "Surprised"
        case .love: return "In love"
        case .cheeky: return "Cheeky"
        case .nohat: return "None"
        case .sprout: return "Sprout"
        case .daisy: return "Daisy"
        case .beanie: return "Beanie"
        case .headphones: return "Headphones"
        case .cap: return "Cap"
        case .ribbon: return "Ribbon"
        case .straw: return "Sun hat"
        case .mushroom: return "Mushroom"
        case .beret: return "Beret"
        case .wizard: return "Wizard"
        case .crown: return "Crown"
        case .noglasses: return "None"
        case .round: return "Round"
        case .square: return "Square"
        case .hearts: return "Hearts"
        case .goggles: return "Goggles"
        case .monocle: return "Monocle"
        case .noneck: return "None"
        case .bowtie: return "Bow tie"
        case .scarf: return "Scarf"
        case .bell: return "Bell"
        case .pearls: return "Pearls"
        case .bandana: return "Bandana"
        }
    }

    var reward: FrogReward? {
        switch self {
        case .tiger: return .streak3
        case .horned: return .streak14
        case .starry: return .streak30
        case .lagoon: return .minutes5
        case .rose: return .streak2
        case .blueberry: return .hours2
        case .moonlight: return .hours10
        case .surprise: return .firstList
        case .love: return .book1
        case .cheeky: return .minutes30
        case .straw: return .enableSource
        case .mushroom: return .streak7
        case .beret: return .books10
        case .wizard: return .hours100
        case .crown: return .streak60
        case .monocle: return .hours50
        case .pearls: return .firstBookmark
        case .bandana: return .books3
        default: return nil
        }
    }

    func available(_ earned: Set<FrogReward>) -> Bool {
        guard let reward else { return true }
        return earned.contains(reward)
    }
}

/// One independent choice per part. Only an earned, validated draft can become the saved look.
struct FrogAvatar: Equatable {
    private let choices: [FrogChoice]
    static let original = FrogAvatar(choices: [.pond, .leaf, .happy, .nohat, .noglasses, .noneck])

    subscript(_ part: FrogPart) -> FrogChoice { choices[part.rawValue] }

    func selecting(_ choice: FrogChoice) -> Self {
        Self(choices: choices.map { $0.part == choice.part ? choice : $0 })
    }

    func isAvailable(_ earned: Set<FrogReward>) -> Bool { choices.allSatisfy { $0.available(earned) } }
    var stored: String { "v1|" + choices.map(\.rawValue).joined(separator: "|") }

    func randomized(earned: Set<FrogReward>) -> Self {
        let result = Self(choices: FrogPart.allCases.map { part in
            part.choices.filter { $0.available(earned) }.randomElement() ?? Self.original[part]
        })
        guard result == self else { return result }
        return selecting(self[.color] == .leaf ? .mint : .leaf)
    }

    static func restore(_ value: String?, earned: Set<FrogReward>) -> Self {
        guard let fields = value?.split(separator: "|", maxSplits: FrogPart.allCases.count + 1, omittingEmptySubsequences: false),
              fields.count == FrogPart.allCases.count + 1, fields.first == "v1" else { return .original }
        return Self(choices: FrogPart.allCases.map { part in
            guard let choice = FrogChoice(rawValue: String(fields[part.rawValue + 1])),
                  choice.part == part, choice.available(earned) else { return Self.original[part] }
            return choice
        })
    }
}
