import AVFoundation
import AudioToolbox
import XCTest
@testable import MyAudiobooks

final class BalanceNeutralPathTests: XCTestCase {
    private func unit(channels: AVAudioChannelCount) throws -> AttenuationBalanceAudioUnit {
        let node = makeAttenuationBalanceNode()
        let unit = try XCTUnwrap(node.auAudioUnit as? AttenuationBalanceAudioUnit)
        try unit.inputBusses[0].setFormat(XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: channels)))
        try unit.outputBusses[0].setFormat(XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 2)))
        unit.maximumFramesToRender = 16
        try unit.allocateRenderResources()
        return unit
    }
    func testNeutralStereoPreservesExactSamplesAndCrossChannelAliases() throws {
        let unit = try unit(channels: 2)
        defer { unit.deallocateRenderResources() }
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 2))
        let output = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 16))
        output.frameLength = 16
        let samples = try XCTUnwrap(output.floatChannelData)
        let originalLeft: [Float] = [0, -0.0, 0.5, -0.25, 1, -1, .leastNormalMagnitude, .leastNonzeroMagnitude]
        let originalRight = Array(originalLeft.reversed())
        for crossAlias in [false, true] {
            for index in 0..<16 {
                samples[0][index] = originalLeft[index % 8]
                samples[1][index] = originalRight[index % 8]
            }
            let left = samples[0], right = samples[1]
            let pull: AURenderPullInputBlock = { _, _, frames, _, data in
                let buffers = UnsafeMutableAudioBufferListPointer(data)
                buffers[0].mData = UnsafeMutableRawPointer(crossAlias ? right : left)
                buffers[1].mData = UnsafeMutableRawPointer(crossAlias ? left : right)
                for index in 0..<2 { buffers[index].mDataByteSize = frames * 4 }
                return noErr
            }
            var flags: AudioUnitRenderActionFlags = []
            var timestamp = AudioTimeStamp()
            XCTAssertEqual(unit.internalRenderBlock(&flags, &timestamp, 16, 0, output.mutableAudioBufferList, nil, pull), noErr)
            for index in 0..<16 {
                XCTAssertEqual(samples[0][index].bitPattern, (crossAlias ? originalRight : originalLeft)[index % 8].bitPattern)
                XCTAssertEqual(samples[1][index].bitPattern, (crossAlias ? originalLeft : originalRight)[index % 8].bitPattern)
            }
        }
    }
    func testReturningToNeutralFinishesRampBeforeExactCopy() throws {
        let unit = try unit(channels: 1)
        defer { unit.deallocateRenderResources() }
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 2))
        let output = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 16))
        output.frameLength = 16
        let samples = try XCTUnwrap(output.floatChannelData)
        let shared = samples[0]
        let pull: AURenderPullInputBlock = { _, _, frames, _, data in
            shared.update(repeating: 0.8, count: Int(frames))
            let input = UnsafeMutableAudioBufferListPointer(data)
            input[0].mData = UnsafeMutableRawPointer(shared)
            input[0].mDataByteSize = frames * 4
            return noErr
        }
        var flags: AudioUnitRenderActionFlags = []
        var timestamp = AudioTimeStamp()
        func render() {
            XCTAssertEqual(unit.internalRenderBlock(&flags, &timestamp, 16, 0, output.mutableAudioBufferList, nil, pull), noErr)
        }
        unit.balance = 0.5
        for _ in 0..<56 { render() }
        XCTAssertEqual(samples[0][15], 0.4, accuracy: 0.0001)
        unit.balance = 0
        render()
        XCTAssertGreaterThan(samples[0][15], 0.4)
        XCTAssertLessThan(samples[0][15], 0.8)
        for _ in 0..<56 { render() }
        render()
        for index in 0..<16 {
            XCTAssertEqual(samples[0][index].bitPattern, Float(0.8).bitPattern)
            XCTAssertEqual(samples[1][index].bitPattern, Float(0.8).bitPattern)
        }
    }
}
