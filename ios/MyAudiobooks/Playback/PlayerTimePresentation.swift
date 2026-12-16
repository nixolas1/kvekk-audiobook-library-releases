import Foundation

typealias PlayerTimeDisplay = PlayerTimeChoice
enum PlayerTimePresentation {
    static func text(_ kind: PlayerTimeDisplay, elapsed: Double, duration: Double?, bookElapsed: Double?, bookDuration: Double?, rate: Double, listeningTime: Bool) -> String {
        func known(_ value: Double?) -> Double? { value.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil } }
        func remaining(_ value: Double?) -> Double? {
            known(value).map { $0 / (listeningTime && rate.isFinite && rate > 0 ? rate : 1) }
        }
        switch kind {
        case .chapterElapsed: return clockLabel(max(0, elapsed))
        case .chapterDuration: return known(duration).map(clockLabel) ?? "--:--"
        case .chapterRemaining: return remaining(duration.map { max(0, $0 - elapsed) }).map { "−" + clockLabel($0) } ?? "--:--"
        case .bookElapsed: return known(bookElapsed).map(clockLabel) ?? "--:--"
        case .bookDuration: return known(bookDuration).map(clockLabel) ?? "--:--"
        case .bookRemaining:
            guard let total = known(bookDuration), total > 0, let position = known(bookElapsed),
                  let value = remaining(max(0, total - position)) else { return "--:--" }
            if position >= total { return "Finished" }
            if value < 60 { return "Under 1 min left" }
            return length(value) + " left"
        case .hidden: return ""
        }
    }
    static func speedLabel(_ value: Double) -> String {
        String(format: "%.2f", value).replacingOccurrences(of: #"\.?0+$"#, with: "", options: .regularExpression) + "×"
    }
    static func length(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds > 0 else { return "under 1 min" }
        let minutes = Int(min((seconds + 30) / 60, 1e9))
        if minutes == 0 { return "Under 1 min" }
        if minutes < 60 { return "\(minutes) min" }
        return minutes % 60 == 0 ? "\(minutes / 60) h" : "\(minutes / 60) h \(minutes % 60) min"
    }
}
enum PlayerSettingChoices {
    static let speeds: [Double] = [0.75, 1, 1.25, 1.5, 1.75, 2]
    static let sleepMinutes = [5, 10, 15, 20, 25, 30, 40, 50, 60, 75, 90, 120, 150, 180]
    static let fades = [0, 10, 30, 60, 120, 180, 300]
    static func speed(_ value: Double) -> Double { value.isFinite ? min(3, max(0.5, (value * 20).rounded() / 20)) : 1 }
    static func nearestIndex(_ value: Int, in choices: [Int]) -> Int { choices.indices.min { abs(choices[$0] - value) < abs(choices[$1] - value) } ?? 0 }
}
