import AVFoundation

protocol AudioSessionTransitioning: Sendable {
    func activate() async throws
    func deactivate() async
}

/// Audio-session transitions are ordered even when a newer user intent invalidates a callback.
@MainActor final class AudioSessionCoordinator {
    private let driver: any AudioSessionTransitioning
    private var tail: Task<Void, Never>?
    private var intent = UUID()
    init(driver: any AudioSessionTransitioning = SystemAudioSessionTransitions()) { self.driver = driver }
    func invalidate() { intent = UUID() }
    func activate(completion: @escaping @MainActor (Result<Void, Error>) -> Void) {
        let token = UUID(); intent = token
        let previous = tail, driver = driver
        tail = Task { [weak self] in
            await previous?.value
            guard self?.intent == token else { return }
            let result: Result<Void, Error>
            do { try await driver.activate(); result = .success(()) } catch { result = .failure(error) }
            guard self?.intent == token else { return }
            completion(result)
        }
    }
    func deactivate() {
        invalidate()
        let previous = tail, driver = driver
        tail = Task { await previous?.value; await driver.deactivate() }
    }
}

private final class SystemAudioSessionTransitions: AudioSessionTransitioning, @unchecked Sendable {
    private let queue = DispatchQueue(label: "app.mybooks.audio-session")
    func activate() async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            queue.async {
                do {
                    let session = AVAudioSession.sharedInstance()
                    try session.setCategory(.playback, mode: .spokenAudio)
                    if #available(iOS 27.0, *) {
                        session.activate(options: []) { activated, error in
                            if let error { continuation.resume(throwing: error) }
                            else if activated { continuation.resume() }
                            else { continuation.resume(throwing: SessionError.notActivated) }
                        }
                    } else { try session.setActive(true); continuation.resume() }
                } catch { continuation.resume(throwing: error) }
            }
        }
    }
    func deactivate() async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            queue.async {
                let session = AVAudioSession.sharedInstance()
                if #available(iOS 27.0, *) {
                    session.deactivate(options: [.notifyOthersOnDeactivation]) { _, _ in continuation.resume() }
                } else { try? session.setActive(false, options: .notifyOthersOnDeactivation); continuation.resume() }
            }
        }
    }
    private enum SessionError: Error { case notActivated }
}
