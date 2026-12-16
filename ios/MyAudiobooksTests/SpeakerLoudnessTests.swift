import AVFoundation
import AudioToolbox
import XCTest
@testable import MyAudiobooks

final class SpeakerLoudnessTests: XCTestCase {
    func testLegacyPreferencesDefaultOffAndNewChoicePersistsGlobally() throws {
        let legacy = try JSONDecoder().decode(PlaybackPreferences.self, from: Data(#"{"rate":1.25,"balance":0.2}"#.utf8))
        XCTAssertEqual(legacy.loudnessLevel, 0)
        XCTAssertEqual(legacy.rate, 1.25)
        let name = "LoudnessTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let store = PlaybackPreferenceStore(defaults: defaults)
        var value = legacy; value.loudnessLevel = 5
        store.save(value)
        XCTAssertEqual(store.load().loudnessLevel, 5)
        value.loudnessLevel = 99; XCTAssertEqual(value.sanitized().loudnessLevel, 5)
        value.loudnessLevel = -2; XCTAssertEqual(value.sanitized().loudnessLevel, 0)
    }
    func testLoudnessAppliesToKnownLocallyRenderedRoutesIncludingHeadphonesAndUSB() {
        let active: [[AVAudioSession.Port]] = [
            [.builtInSpeaker], [.builtInReceiver], [.headphones], [.bluetoothA2DP],
            [.bluetoothHFP], [.usbAudio], [.carAudio], [.builtInSpeaker, .headphones]
        ]
        for ports in active {
            XCTAssertEqual(SpeakerLoudness.effectiveLevel(4, ports: ports), 4)
            XCTAssertEqual(SpeakerLoudness.effectiveLevel(7, ports: ports), 5)
            XCTAssertEqual(SpeakerLoudness.effectiveLevel(-1, ports: ports), 0)
        }
        let inactive: [[AVAudioSession.Port]] = [[], [.airPlay], [.builtInMic], [.headphones, .airPlay]]
        for ports in inactive {
            XCTAssertEqual(SpeakerLoudness.effectiveLevel(4, ports: ports), 0)
        }
    }
    func testCurveIsMonotonicBoundedSilentAndOffIsExact() {
        for level in 0...5 {
            let gain = SpeakerLoudness.gain(level: level)
            var last: Float = 0
            for index in 0...1000 {
                let input = Float(index) / 1000
                let output = SpeakerLoudness.shape(input, gain: gain)
                XCTAssertTrue(output.isFinite)
                XCTAssertGreaterThanOrEqual(output, last)
                XCTAssertLessThanOrEqual(output, 1)
                XCTAssertEqual(SpeakerLoudness.shape(-input, gain: gain), -output)
                if level == 0 { XCTAssertEqual(output.bitPattern, input.bitPattern) }
                last = output
            }
            XCTAssertEqual(SpeakerLoudness.shape(0, gain: gain), 0)
            XCTAssertEqual(SpeakerLoudness.shape(1, gain: gain), 1)
            if level > 0 { XCTAssertGreaterThan(SpeakerLoudness.shape(0.001, gain: gain), 0.001) }
        }
    }
    func testActualMonoStereoRenderRampsBoostAndReturnsToExactNeutralCopy() throws {
        for channels: AVAudioChannelCount in [1, 2] {
            let node = makeAttenuationBalanceNode()
            let unit = try XCTUnwrap(node.auAudioUnit as? AttenuationBalanceAudioUnit)
            let inputFormat = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: channels))
            let stereo = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 2))
            try unit.inputBusses[0].setFormat(inputFormat); try unit.outputBusses[0].setFormat(stereo)
            unit.maximumFramesToRender = 1024
            try unit.allocateRenderResources()
            defer { unit.deallocateRenderResources() }
            let output = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: stereo, frameCapacity: 1024))
            output.frameLength = 1024
            let samples = try XCTUnwrap(output.floatChannelData)
            let pull: AURenderPullInputBlock = { _, _, frames, _, data in
                let input = UnsafeMutableAudioBufferListPointer(data)
                for channel in input.indices {
                    let p = input[channel].mData!.assumingMemoryBound(to: Float.self)
                    p.update(repeating: channel == 0 ? 0.1 : -0.2, count: Int(frames))
                }
                return noErr
            }
            var flags: AudioUnitRenderActionFlags = []
            var time = AudioTimeStamp()
            func render() { XCTAssertEqual(unit.internalRenderBlock(&flags, &time, 1024, 0, output.mutableAudioBufferList, nil, pull), noErr) }
            unit.loudnessLevel = 5; render()
            XCTAssertEqual(samples[0][0].bitPattern, Float(0.1).bitPattern, "Unknown routes default to denial")
            unit.loudnessAllowed = true
            unit.loudnessLevel = 5; render()
            XCTAssertGreaterThan(samples[0][0], 0.1)
            XCTAssertLessThan(samples[0][0], samples[0][880])
            XCTAssertEqual(samples[0][881], SpeakerLoudness.shape(0.1, gain: SpeakerLoudness.gain(level: 5)), accuracy: 0.00001)
            XCTAssertEqual(samples[1][1023], SpeakerLoudness.shape(channels == 1 ? 0.1 : -0.2, gain: SpeakerLoudness.gain(level: 5)), accuracy: 0.00001)
            unit.loudnessLevel = 0; render()
            XCTAssertGreaterThan(samples[0][0], 0.1)
            XCTAssertEqual(samples[0][881].bitPattern, Float(0.1).bitPattern)
            render()
            XCTAssertEqual(samples[0][0].bitPattern, Float(0.1).bitPattern)
            XCTAssertEqual(samples[1][1023].bitPattern, Float(channels == 1 ? 0.1 : -0.2).bitPattern)
            // Route denial wins immediately both during a level ramp and at steady boost.
            unit.balance = 0.5
            for activeFrames in [16, 1024] {
                unit.loudnessAllowed = true; unit.loudnessLevel = 5
                XCTAssertEqual(unit.internalRenderBlock(&flags, &time, AUAudioFrameCount(activeFrames), 0, output.mutableAudioBufferList, nil, pull), noErr)
                unit.loudnessAllowed = false
                render()
                // Balance retains its independent ramp and settles within this block.
                XCTAssertEqual(samples[0][881], 0.05, accuracy: 0.00001)
                XCTAssertLessThanOrEqual(samples[0][0], 0.1)
                XCTAssertEqual(samples[1][0].bitPattern, Float(channels == 1 ? 0.1 : -0.2).bitPattern)
                XCTAssertEqual(samples[1][1023].bitPattern, Float(channels == 1 ? 0.1 : -0.2).bitPattern)
            }
        }
    }
}
