import Foundation

/// Original quiet confirmation tone, generated in memory; no bundled third-party audio.
enum SleepConfirmationTone {
    static func wav() -> Data {
        let sampleRate = 22050
        let count = sampleRate / 6
        var pcm = Data(capacity: count * 2)
        for frame in 0..<count {
            let t = Double(frame) / Double(sampleRate)
            let envelope = min(1, Double(frame) / 220) * min(1, Double(count - frame) / 660)
            var sample = Int16(sin(2 * .pi * 880 * t) * envelope * 16000).littleEndian
            withUnsafeBytes(of: &sample) { pcm.append(contentsOf: $0) }
        }
        var result = Data()
        func ascii(_ value: String) { result.append(contentsOf: value.utf8) }
        func u32(_ value: UInt32) { var v = value.littleEndian; withUnsafeBytes(of: &v) { result.append(contentsOf: $0) } }
        func u16(_ value: UInt16) { var v = value.littleEndian; withUnsafeBytes(of: &v) { result.append(contentsOf: $0) } }
        ascii("RIFF"); u32(UInt32(36 + pcm.count)); ascii("WAVEfmt "); u32(16)
        u16(1); u16(1); u32(UInt32(sampleRate)); u32(UInt32(sampleRate * 2)); u16(2); u16(16)
        ascii("data"); u32(UInt32(pcm.count)); result.append(pcm)
        return result
    }
}
