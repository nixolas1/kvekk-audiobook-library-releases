import AVFoundation

struct OutputEqualizerPreset: Codable, Equatable {
    var enabled: Bool
    var gains: [Float]
    // Older EQ-only entries follow the portable defaults until the first edit.
    var pitchSemitones: Float? = nil
    var balance: Float? = nil
}

struct OutputEqualizerStore {
    let defaults: UserDefaults
    static let key = "playback.output-eq.local.v1"
    func profiles() -> [String: OutputEqualizerPreset] {
        guard let data = defaults.data(forKey: Self.key) else { return [:] }
        return (try? JSONDecoder().decode([String: OutputEqualizerPreset].self, from: data)) ?? [:]
    }
    func save(_ preset: OutputEqualizerPreset, for key: String) {
        var values = profiles()
        values[key] = preset
        if let data = try? JSONEncoder().encode(values) { defaults.set(data, forKey: Self.key) }
    }
    static func currentRoute() -> (key: String, name: String)? {
        let outputs = AVAudioSession.sharedInstance().currentRoute.outputs
        guard !outputs.isEmpty, outputs.allSatisfy({ !$0.uid.isEmpty }) else { return nil }
        return (outputs.map { $0.portType.rawValue + ":" + $0.uid }.sorted().joined(separator: "|"),
                outputs.map(\.portName).joined(separator: ", "))
    }
}
