import CoreMotion
import Foundation

private final class SnoozeDetectorBox: @unchecked Sendable {
    // Accessed exclusively by the monitor's serial operation queue.
    var detector = SleepSnoozeDetector()
}

@MainActor
final class SleepMotionMonitor {
    private let manager = CMMotionManager()
    private let queue: OperationQueue = {
        let queue = OperationQueue()
        queue.name = "MyAudiobooks.sleep-motion"
        queue.maxConcurrentOperationCount = 1
        return queue
    }()
    private var generation = UUID()
    private(set) var active = false
    var onSnooze: (() -> Void)?
    var onError: ((String) -> Void)?
    var available: Bool { manager.isAccelerometerAvailable }

    func start() {
        guard available, !active else { return }
        generation = UUID()
        let token = generation
        let state = SnoozeDetectorBox()
        active = true
        manager.accelerometerUpdateInterval = 0.02
        manager.startAccelerometerUpdates(to: queue) { [weak self] data, error in
            if let error {
                let message = error.localizedDescription
                Task { @MainActor [weak self] in
                    guard let self, self.generation == token else { return }
                    self.stop()
                    self.onError?(message)
                }
            } else if let data, state.detector.sample(x: data.acceleration.x, y: data.acceleration.y,
                                                      z: data.acceleration.z, at: data.timestamp) {
                Task { @MainActor [weak self] in
                    guard let self, self.generation == token else { return }
                    self.onSnooze?()
                }
            }
        }
    }
    func stop() {
        guard active else { return }
        generation = UUID()
        manager.stopAccelerometerUpdates()
        queue.cancelAllOperations()
        active = false
    }
    deinit { manager.stopAccelerometerUpdates(); queue.cancelAllOperations() }
}
