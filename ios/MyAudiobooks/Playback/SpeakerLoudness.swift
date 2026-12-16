import AVFoundation

/// Saved globally for audio rendered through the local DSP graph.
/// The memoryless Android curve lifts quiet samples without clipping peaks or AGC pumping.
enum SpeakerLoudness {
    static func effectiveLevel(_ saved: Int, ports: [AVAudioSession.Port]) -> Int {
        let local: Set<AVAudioSession.Port> = [
            .builtInSpeaker, .builtInReceiver, .headphones, .lineOut, .usbAudio,
            .bluetoothA2DP, .bluetoothHFP, .bluetoothLE, .carAudio, .HDMI, .displayPort
        ]
        return !ports.isEmpty && ports.allSatisfy(local.contains) ? min(5, max(0, saved)) : 0
    }
    static func gain(level: Int) -> Float { pow(10, Float(min(5, max(0, level))) * 2 / 20) }
    @inline(__always) static func shape(_ sample: Float, gain: Float) -> Float {
        if gain == 1 { return sample }
        let magnitude = min(1, abs(sample))
        let shaped = min(1, magnitude * gain / (1 + (gain - 1) * magnitude))
        return sample.sign == .minus ? -shaped : shaped
    }
}
