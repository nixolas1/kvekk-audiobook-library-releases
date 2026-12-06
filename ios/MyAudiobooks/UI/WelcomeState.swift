import Foundation
import Observation

/// Captured before bootstrap writes so an existing empty installation stays uninterrupted.
@MainActor @Observable final class WelcomeState {
    enum Disposition: String { case pending, existing, skipped, complete }
    private let defaults: UserDefaults
    private(set) var disposition: Disposition
    private(set) var step: Int
    init(defaults: UserDefaults, existingInstallation: Bool) {
        self.defaults = defaults
        disposition = defaults.string(forKey: "welcome.disposition.v1").flatMap(Disposition.init(rawValue:)) ?? (existingInstallation ? .existing : .pending)
        step = min(3, max(0, defaults.integer(forKey: "welcome.step.v1")))
        defaults.set(disposition.rawValue, forKey: "welcome.disposition.v1")
    }
    func move(to page: Int) { step = min(3, max(0, page)); defaults.set(step, forKey: "welcome.step.v1") }
    func finish(skipped: Bool) { disposition = skipped ? .skipped : .complete; defaults.set(disposition.rawValue, forKey: "welcome.disposition.v1") }
    var draft: Set<String>? { defaults.stringArray(forKey: "welcome.sources.v1").map(Set.init) }
    func saveDraft(_ ids: Set<String>) { defaults.set(ids.sorted(), forKey: "welcome.sources.v1") }
    static func hasExistingInstallation(defaults: UserDefaults, libraryURL: URL? = nil) -> Bool {
        let prefixes = ["sources.", "audible.", "playback.", "library.", "torbox.", "libby.", "manual."]
        if defaults.dictionaryRepresentation().keys.contains(where: { key in prefixes.contains(where: key.hasPrefix) }) { return true }
        if let libraryURL { return FileManager.default.fileExists(atPath: libraryURL.path) }
        let support = URL.applicationSupportDirectory
        return ((try? FileManager.default.contentsOfDirectory(at: support, includingPropertiesForKeys: nil)) ?? []).contains { ["store", "sqlite"].contains($0.pathExtension) }
    }
}
