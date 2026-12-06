import AVFoundation
import AudioToolbox
import XCTest
@testable import MyAudiobooks

final class BalanceAudioUnitTests: XCTestCase {
    private func render(balance: Float, channels: AVAudioChannelCount) throws -> [[Float]] {
        let engine = AVAudioEngine()
        let inputFormat = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: channels))
        let outputFormat = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 2))
        let source = AVAudioSourceNode(format: inputFormat) { _, _, frames, data in
            let buffers = UnsafeMutableAudioBufferListPointer(data)
            for channel in buffers.indices {
                guard let samples = buffers[channel].mData?.assumingMemoryBound(to: Float.self) else { return noErr }
                samples.update(repeating: channel == 0 ? 0.8 : 0.4, count: Int(frames))
            }
            return noErr
        }
        let node = makeAttenuationBalanceNode()
        let unit = try XCTUnwrap(node.auAudioUnit as? AttenuationBalanceAudioUnit)
        unit.balance = balance
        engine.attach(source)
        engine.attach(node)
        engine.connect(source, to: node, format: inputFormat)
        engine.connect(node, to: engine.mainMixerNode, format: outputFormat)
        try engine.enableManualRenderingMode(.offline, format: outputFormat, maximumFrameCount: 512)
        try engine.start()
        defer { engine.stop() }
        let output = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: outputFormat, frameCapacity: 512))
        for _ in 0..<4 { XCTAssertEqual(try engine.renderOffline(512, to: output), .success) }
        let samples = try XCTUnwrap(output.floatChannelData)
        return [Array(UnsafeBufferPointer(start: samples[0], count: 512)),
                Array(UnsafeBufferPointer(start: samples[1], count: 512))]
    }

    func testStereoAttenuatesOneChannelWithoutBoostOrCrossfeed() throws {
        for balance: Float in [-1, -0.25, 0, 0.25, 1] {
            let result = try render(balance: balance, channels: 2)
            let expectedLeft: Float = 0.8 * (1 - max(balance, 0))
            let expectedRight: Float = 0.4 * (1 + min(balance, 0))
            for index in result[0].indices {
                XCTAssertEqual(result[0][index], expectedLeft, accuracy: 0.0001)
                XCTAssertEqual(result[1][index], expectedRight, accuracy: 0.0001)
            }
        }
    }

    func testMonoIsExplicitlyDuplicatedThenBalanced() throws {
        for balance: Float in [-1, 0, 1] {
            let result = try render(balance: balance, channels: 1)
            XCTAssertEqual(result[0].last!, 0.8 * (1 - max(balance, 0)), accuracy: 0.0001)
            XCTAssertEqual(result[1].last!, 0.8 * (1 + min(balance, 0)), accuracy: 0.0001)
        }
    }

    func testRBJGoldenBandCentersAndBoostHeadroom() {
        let sampleRate = 44100.0
        // Golden identities from Android SoundDsp's Q=1 RBJ implementation:
        // shelves have half the gain at the center; peaks have the full gain.
        for (index, expectedDB) in [(0, 3.0), (2, 6.0), (4, 3.0)] {
            let filter = EqualizerResponse.coefficient(band: index, gain: 6, sampleRate: sampleRate)
            let db = 20 * log10(filter.magnitude(at: Double(EqualizerResponse.frequencies[index]), sampleRate: sampleRate))
            XCTAssertEqual(db, expectedDB, accuracy: 0.000001)
        }
        XCTAssertEqual(EqualizerResponse.headroom(gains: [0, 0, 0, 0, 0], sampleRate: sampleRate, enabled: true), 1)
        XCTAssertEqual(EqualizerResponse.headroom(gains: [-6, -6, -6, -6, -6], sampleRate: sampleRate, enabled: true), 1, accuracy: 0.00001)
        let bassBoost = EqualizerResponse.headroom(gains: [6, 0, 0, 0, 0], sampleRate: sampleRate, enabled: true)
        XCTAssertEqual(bassBoost, 0.5013, accuracy: 0.001)
        XCTAssertEqual(EqualizerResponse.headroom(gains: [12, 12, 12, 12, 12], sampleRate: sampleRate, enabled: false), 1)
    }

    func testMonoInputMayAliasLeftOutputWithoutCascadingLeftGain() throws {
        let node = makeAttenuationBalanceNode()
        let unit = try XCTUnwrap(node.auAudioUnit as? AttenuationBalanceAudioUnit)
        let mono = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 1))
        let stereo = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 2))
        try unit.inputBusses[0].setFormat(mono)
        try unit.outputBusses[0].setFormat(stereo)
        unit.maximumFramesToRender = 16
        unit.balance = 0.5
        try unit.allocateRenderResources()
        defer { unit.deallocateRenderResources() }
        let output = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: stereo, frameCapacity: 16))
        output.frameLength = 16
        let samples = try XCTUnwrap(output.floatChannelData)
        samples[0].update(repeating: 0.8, count: 16)
        samples[1].update(repeating: 0, count: 16)
        let sharedInput = samples[0]
        var flags: AudioUnitRenderActionFlags = []
        var timestamp = AudioTimeStamp()
        timestamp.mFlags = .sampleTimeValid
        let pull: AURenderPullInputBlock = { _, _, frames, _, data in
            let input = UnsafeMutableAudioBufferListPointer(data)
            input[0].mData = UnsafeMutableRawPointer(sharedInput)
            input[0].mDataByteSize = frames * 4
            return noErr
        }
        let render = unit.internalRenderBlock
        XCTAssertEqual(render(&flags, &timestamp, 16, 0, output.mutableAudioBufferList, nil, pull), noErr)
        XCTAssertEqual(samples[0][15], 0.4, accuracy: 0.0001)
        XCTAssertEqual(samples[1][15], 0.8, accuracy: 0.0001)
        XCTAssertEqual(render(&flags, &timestamp, 17, 0, output.mutableAudioBufferList, nil, pull), kAudioUnitErr_TooManyFramesToProcess)
    }
}
