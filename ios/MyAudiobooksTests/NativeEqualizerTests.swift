import AVFoundation
import AudioToolbox
import XCTest
@testable import MyAudiobooks

final class NativeEqualizerTests: XCTestCase {
    /// Measures Apple's actual filters rather than assuming their coefficients match RBJ.
    /// A finite swept sine is evidence for these profiles, not a universal intersample-peak guarantee.
    func testCompensatedNativeBoostProfilesKeepSweptSineBelowFullScale() throws {
        for gains: [Float] in [[12, 12, 12, 12, 12], [12, 0, 0, 0, 12], [0, 12, 12, 12, 0]] {
            let engine = AVAudioEngine()
            let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 1))
            var sampleIndex = 0
            let duration = 3.0
            let source = AVAudioSourceNode(format: format) { _, _, frames, list in
                let buffers = UnsafeMutableAudioBufferListPointer(list)
                let samples = buffers[0].mData!.assumingMemoryBound(to: Float.self)
                let growth = log(20000.0 / 20.0) / duration
                for frame in 0..<Int(frames) {
                    let time = Double(sampleIndex) / 44100
                    let phase = 2 * Double.pi * 20 / growth * (exp(growth * min(duration, time)) - 1)
                    let fade = min(1, time / 0.02)
                    samples[frame] = time < duration ? Float(0.95 * fade * sin(phase)) : 0
                    sampleIndex += 1
                }
                return noErr
            }
            let eq = AVAudioUnitEQ(numberOfBands: 5)
            for (index, band) in eq.bands.enumerated() {
                band.filterType = index == 0 ? .lowShelf : index == 4 ? .highShelf : .parametric
                band.frequency = EqualizerResponse.frequencies[index]
                band.bandwidth = 1.388484
                band.gain = gains[index]
                band.bypass = false
            }
            eq.globalGain = 20 * log10(EqualizerResponse.headroom(gains: gains, sampleRate: 44100, enabled: true))
            engine.attach(source); engine.attach(eq)
            engine.connect(source, to: eq, format: format)
            engine.connect(eq, to: engine.mainMixerNode, format: format)
            try engine.enableManualRenderingMode(.offline, format: format, maximumFrameCount: 512)
            try engine.start()
            let output = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 512))
            var peak: Float = 0
            for _ in 0..<270 {
                XCTAssertEqual(try engine.renderOffline(512, to: output), .success)
                let samples = try XCTUnwrap(output.floatChannelData)[0]
                for index in 0..<Int(output.frameLength) { peak = max(peak, abs(samples[index])) }
            }
            engine.stop()
            XCTAssertGreaterThan(peak, 0.1, "No meaningful audio was rendered for \(gains)")
            XCTAssertLessThanOrEqual(peak, 1, "Native compensated peak \(peak) for \(gains)")
        }
    }
}
