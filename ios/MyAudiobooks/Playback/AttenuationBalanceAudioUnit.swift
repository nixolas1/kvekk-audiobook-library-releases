import AVFoundation
import AudioToolbox
import Synchronization

private enum BalanceComponent {
    static let description = AudioComponentDescription(componentType: kAudioUnitType_Effect,
        componentSubType: 0x6d62616c, componentManufacturer: 0x6d626f6b, componentFlags: 0, componentFlagsMask: 0)
    static let registration: Void = {
        AUAudioUnit.registerSubclass(AttenuationBalanceAudioUnit.self, as: description,
                                    name: "Kvekk: Attenuation balance", version: 1)
    }()
}

func makeAttenuationBalanceNode() -> AVAudioUnitEffect {
    _ = BalanceComponent.registration
    return AVAudioUnitEffect(audioComponentDescription: BalanceComponent.description)
}

/// Exact attenuation-only balance. Render resources own raw sample buffers and a
/// separate pull descriptor, so upstream descriptor changes can't mutate an
/// AVAudioPCMBuffer owner or reset its byte lengths. The block captures only the
/// render state, avoiding an AU -> cached block -> AU ownership cycle.
final class AttenuationBalanceAudioUnit: AUAudioUnit {
    private let state = BalanceRenderState()
    private let inputBus: AUAudioUnitBus
    private let outputBus: AUAudioUnitBus
    private var inputs: AUAudioUnitBusArray!
    private var outputs: AUAudioUnitBusArray!
    var balance: Float {
        get { state.balance }
        set { state.balance = newValue }
    }
    var loudnessAllowed: Bool {
        get { state.loudnessAllowed }
        set { state.loudnessAllowed = newValue }
    }
    var loudnessLevel: Int {
        get { state.loudnessLevel }
        set { state.loudnessLevel = newValue }
    }
    override init(componentDescription: AudioComponentDescription, options: AudioComponentInstantiationOptions = []) throws {
        let format = AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 2)!
        inputBus = try AUAudioUnitBus(format: format)
        outputBus = try AUAudioUnitBus(format: format)
        try super.init(componentDescription: componentDescription, options: options)
        inputBus.maximumChannelCount = 2
        outputBus.maximumChannelCount = 2
        inputs = AUAudioUnitBusArray(audioUnit: self, busType: .input, busses: [inputBus])
        outputs = AUAudioUnitBusArray(audioUnit: self, busType: .output, busses: [outputBus])
    }
    override var inputBusses: AUAudioUnitBusArray { inputs }
    override var outputBusses: AUAudioUnitBusArray { outputs }
    override var channelCapabilities: [NSNumber]? { [1, 2, 2, 2] }
    override func allocateRenderResources() throws {
        let input = inputBus.format, output = outputBus.format
        guard (input.channelCount == 1 || input.channelCount == 2), output.channelCount == 2,
              input.sampleRate == output.sampleRate, input.commonFormat == .pcmFormatFloat32,
              output.commonFormat == .pcmFormatFloat32, !input.isInterleaved, !output.isInterleaved else {
            throw NSError(domain: NSOSStatusErrorDomain, code: Int(kAudioUnitErr_FormatNotSupported))
        }
        try super.allocateRenderResources()
        do {
            try state.prepare(frames: maximumFramesToRender, channels: Int(input.channelCount), sampleRate: output.sampleRate)
        } catch {
            state.releaseResources()
            super.deallocateRenderResources()
            throw error
        }
    }
    override func deallocateRenderResources() {
        state.releaseResources()
        super.deallocateRenderResources()
    }
    override var internalRenderBlock: AUInternalRenderBlock {
        let state = self.state
        return { flags, timestamp, frames, _, outputData, _, pullInput in
            state.render(flags: flags, timestamp: timestamp, frames: frames, outputData: outputData, pullInput: pullInput)
        }
    }
}

private final class BalanceRenderState {
    private let balanceBits = Atomic<UInt32>(Float(0).bitPattern)
    private let loudness = Atomic<Int32>(0)
    private let speakerAllowed = Atomic<Bool>(false)
    var loudnessAllowed: Bool {
        get { speakerAllowed.load(ordering: .acquiring) }
        set { speakerAllowed.store(newValue, ordering: .releasing) }
    }
    private var targetLoudness = 0
    private var currentBoost: Float = 1
    private var boostStep: Float = 0
    private var boostRampRemaining = 0
    var loudnessLevel: Int {
        get { Int(loudness.load(ordering: .relaxed)) }
        set { loudness.store(Int32(min(5, max(0, newValue))), ordering: .relaxed) }
    }
    private var inputLeft: UnsafeMutablePointer<Float>?
    private var inputRight: UnsafeMutablePointer<Float>?
    private var outputLeft: UnsafeMutablePointer<Float>?
    private var outputRight: UnsafeMutablePointer<Float>?
    private var pullList: UnsafeMutableAudioBufferListPointer?
    private var capacity: AUAudioFrameCount = 0
    private var channels = 0
    private var currentLeft: Float = 1
    private var currentRight: Float = 1
    private var targetBalance: Float = 0
    private var stepLeft: Float = 0
    private var stepRight: Float = 0
    private var rampRemaining = 0
    private var rampFrames = 882
    var balance: Float {
        get { Float(bitPattern: balanceBits.load(ordering: .relaxed)) }
        set { balanceBits.store((newValue.isFinite ? min(1, max(-1, newValue)) : 0).bitPattern, ordering: .relaxed) }
    }
    deinit { releaseResources() }
    func prepare(frames: AUAudioFrameCount, channels: Int, sampleRate: Double) throws {
        releaseResources()
        inputLeft = calloc(Int(frames), MemoryLayout<Float>.stride)?.bindMemory(to: Float.self, capacity: Int(frames))
        inputRight = calloc(Int(frames), MemoryLayout<Float>.stride)?.bindMemory(to: Float.self, capacity: Int(frames))
        outputLeft = calloc(Int(frames), MemoryLayout<Float>.stride)?.bindMemory(to: Float.self, capacity: Int(frames))
        outputRight = calloc(Int(frames), MemoryLayout<Float>.stride)?.bindMemory(to: Float.self, capacity: Int(frames))
        guard inputLeft != nil, inputRight != nil, outputLeft != nil, outputRight != nil else {
            releaseResources()
            throw NSError(domain: NSOSStatusErrorDomain, code: Int(kAudioUnitErr_FailedInitialization))
        }
        pullList = AudioBufferList.allocate(maximumBuffers: channels)
        self.channels = channels
        capacity = frames
        rampFrames = max(1, Int(sampleRate * 0.02))
        targetBalance = balance
        currentLeft = 1 - max(targetBalance, 0)
        currentRight = 1 + min(targetBalance, 0)
        rampRemaining = 0
        targetLoudness = loudnessAllowed ? loudnessLevel : 0
        currentBoost = SpeakerLoudness.gain(level: targetLoudness)
        boostRampRemaining = 0
    }
    func releaseResources() {
        free(inputLeft); free(inputRight); free(outputLeft); free(outputRight)
        if let pullList { free(pullList.unsafeMutablePointer) }
        inputLeft = nil; inputRight = nil; outputLeft = nil; outputRight = nil; pullList = nil
        capacity = 0
    }
    func render(flags: UnsafeMutablePointer<AudioUnitRenderActionFlags>, timestamp: UnsafePointer<AudioTimeStamp>,
                frames: AUAudioFrameCount, outputData: UnsafeMutablePointer<AudioBufferList>,
                pullInput: AURenderPullInputBlock?) -> AUAudioUnitStatus {
        guard capacity > 0, let input = pullList, let pullInput else { return kAudioUnitErr_CannotDoInCurrentContext }
        guard frames <= capacity else { return kAudioUnitErr_TooManyFramesToProcess }
        let output = UnsafeMutableAudioBufferListPointer(outputData)
        guard output.count == 2 else { return kAudioUnitErr_FormatNotSupported }
        let bytes = frames * UInt32(MemoryLayout<Float>.stride)
        input.count = channels
        for index in 0..<channels {
            input[index].mNumberChannels = 1
            input[index].mData = index == 0 ? UnsafeMutableRawPointer(inputLeft) : UnsafeMutableRawPointer(inputRight)
            input[index].mDataByteSize = bytes
        }
        let status = pullInput(flags, timestamp, frames, 0, input.unsafeMutablePointer)
        guard status == noErr else { return status }
        for index in 0..<2 {
            if output[index].mData == nil {
                output[index].mData = index == 0 ? UnsafeMutableRawPointer(outputLeft) : UnsafeMutableRawPointer(outputRight)
            }
            output[index].mDataByteSize = bytes
        }
        guard let sourceL = input[0].mData?.assumingMemoryBound(to: Float.self),
              let sourceR = input[channels == 1 ? 0 : 1].mData?.assumingMemoryBound(to: Float.self),
              let destL = output[0].mData?.assumingMemoryBound(to: Float.self),
              let destR = output[1].mData?.assumingMemoryBound(to: Float.self) else { return kAudioUnitErr_InvalidPropertyValue }
        let requested = balance
        if requested != targetBalance {
            targetBalance = requested
            rampRemaining = rampFrames
            stepLeft = ((1 - max(requested, 0)) - currentLeft) / Float(rampFrames)
            stepRight = ((1 + min(requested, 0)) - currentRight) / Float(rampFrames)
        }
        let allowed = loudnessAllowed
        if !allowed {
            // A new route must never inherit a speaker boost ramp. Previously
            // queued device output cannot be changed; this block is identity immediately.
            currentBoost = 1; targetLoudness = 0; boostRampRemaining = 0
        }
        let requestedLoudness = allowed ? loudnessLevel : 0
        if requestedLoudness != targetLoudness {
            targetLoudness = requestedLoudness
            boostRampRemaining = rampFrames
            boostStep = (SpeakerLoudness.gain(level: requestedLoudness) - currentBoost) / Float(rampFrames)
        }
        // Preserve live ramps, including their final frame. A neutral steady block
        // can copy exact sample bits instead of multiplying every sample by one.
        // Cross-channel aliases retain the sample-pair kernel below.
        let leftStart = UInt(bitPattern: destL), rightSource = UInt(bitPattern: sourceR)
        let leftEnd = leftStart + UInt(bytes), rightSourceEnd = rightSource + UInt(bytes)
        let leftOverwritesRight = leftStart < rightSourceEnd && rightSource < leftEnd
        if rampRemaining == 0, boostRampRemaining == 0, currentBoost == 1, currentLeft == 1, currentRight == 1,
           destL == sourceL || !leftOverwritesRight {
            memmove(destL, sourceL, Int(bytes))
            memmove(destR, sourceR, Int(bytes))
            return noErr
        }
        for frame in 0..<Int(frames) {
            if rampRemaining > 0 {
                currentLeft += stepLeft; currentRight += stepRight; rampRemaining -= 1
                if rampRemaining == 0 {
                    currentLeft = 1 - max(targetBalance, 0)
                    currentRight = 1 + min(targetBalance, 0)
                }
            }
            if boostRampRemaining > 0 {
                currentBoost += boostStep; boostRampRemaining -= 1
                if boostRampRemaining == 0 { currentBoost = SpeakerLoudness.gain(level: targetLoudness) }
            }
            // Snapshot BOTH input samples before either output write. This also
            // handles mono input aliasing the left output without crossfeed.
            let left = sourceL[frame], right = sourceR[frame]
            destL[frame] = SpeakerLoudness.shape(left * currentLeft, gain: currentBoost)
            destR[frame] = SpeakerLoudness.shape(right * currentRight, gain: currentBoost)
        }
        return noErr
    }
}
