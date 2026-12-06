import Foundation

/// Android's RBJ reference curve for band roles and conservative combined-boost
/// compensation. AVAudioUnitEQ uses native filters; coefficients aren't asserted
/// sample-identical to Android's PCM16 kernel.
enum EqualizerResponse {
    static let frequencies: [Float] = [150, 500, 1500, 4000, 8000]
    static let labels = ["Bass · 150 Hz", "Low mids · 500 Hz", "Voice · 1.5 kHz", "Presence · 4 kHz", "Treble · 8 kHz"]

    struct Biquad {
        var b0: Double, b1: Double, b2: Double, a1: Double, a2: Double
        func magnitude(at hz: Double, sampleRate: Double) -> Double {
            let w = 2 * Double.pi * hz / sampleRate
            let nr = b0 + b1 * cos(w) + b2 * cos(2 * w)
            let ni = -(b1 * sin(w) + b2 * sin(2 * w))
            let dr = 1 + a1 * cos(w) + a2 * cos(2 * w)
            let di = -(a1 * sin(w) + a2 * sin(2 * w))
            return sqrt((nr * nr + ni * ni) / (dr * dr + di * di))
        }
    }

    static func coefficient(band: Int, gain: Float, sampleRate: Double) -> Biquad {
        guard abs(gain) >= 0.001, frequencies.indices.contains(band), sampleRate > 0 else {
            return Biquad(b0: 1, b1: 0, b2: 0, a1: 0, a2: 0)
        }
        let frequency = min(Double(frequencies[band]), sampleRate * 0.45)
        let w = 2 * Double.pi * frequency / sampleRate
        let c = cos(w), s = sin(w), a = pow(10, Double(gain) / 40)
        let b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double
        if band == 0 {
            let t = 2 * sqrt(a) * (s / 2 * sqrt(2))
            b0 = a * ((a + 1) - (a - 1) * c + t)
            b1 = 2 * a * ((a - 1) - (a + 1) * c)
            b2 = a * ((a + 1) - (a - 1) * c - t)
            a0 = (a + 1) + (a - 1) * c + t
            a1 = -2 * ((a - 1) + (a + 1) * c)
            a2 = (a + 1) + (a - 1) * c - t
        } else if band == 4 {
            let t = 2 * sqrt(a) * (s / 2 * sqrt(2))
            b0 = a * ((a + 1) + (a - 1) * c + t)
            b1 = -2 * a * ((a - 1) + (a + 1) * c)
            b2 = a * ((a + 1) + (a - 1) * c - t)
            a0 = (a + 1) - (a - 1) * c + t
            a1 = 2 * ((a - 1) - (a + 1) * c)
            a2 = (a + 1) - (a - 1) * c - t
        } else {
            let alpha = s / 2 // Android's PEAK_Q = 1.
            b0 = 1 + alpha * a; b1 = -2 * c; b2 = 1 - alpha * a
            a0 = 1 + alpha / a; a1 = -2 * c; a2 = 1 - alpha / a
        }
        return Biquad(b0: b0 / a0, b1: b1 / a0, b2: b2 / a0, a1: a1 / a0, a2: a2 / a0)
    }

    static func headroom(gains: [Float], sampleRate: Double, enabled: Bool) -> Float {
        guard enabled, sampleRate > 0 else { return 1 }
        let coefficients = frequencies.indices.map { coefficient(band: $0, gain: gains.indices.contains($0) ? gains[$0] : 0, sampleRate: sampleRate) }
        var peak = 1.0
        let top = min(20000, sampleRate * 0.45)
        for index in 0...96 {
            let hz = 20 * pow(top / 20, Double(index) / 96)
            let magnitude = coefficients.reduce(1.0) { $0 * $1.magnitude(at: hz, sampleRate: sampleRate) }
            peak = max(peak, magnitude)
        }
        return Float(1 / peak)
    }
}
