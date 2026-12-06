import Foundation

struct SourceLookupTimeout: LocalizedError, Sendable {
    var errorDescription: String? { "This source took too long to respond. Try again, or choose another source." }
}

/// A deadline must finish even if an injected provider ignores cooperative cancellation.
/// The losing operation is cancelled, and can never resume or publish a second result.
enum SourceOperationDeadline {
    static func run<Value: Sendable>(seconds: TimeInterval, operation: @escaping @Sendable () async throws -> Value) async throws -> Value {
        let race = SourceDeadlineRace<Value>()
        return try await withTaskCancellationHandler {
            try Task.checkCancellation()
            return try await withCheckedThrowingContinuation { continuation in
                race.start(continuation: continuation, seconds: seconds, operation: operation)
            }
        } onCancel: { race.finish(.failure(CancellationError())) }
    }
}
private final class SourceDeadlineRace<Value: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<Value, Error>?
    private var result: Result<Value, Error>?
    private var tasks: [Task<Void, Never>] = []
    func start(continuation: CheckedContinuation<Value, Error>, seconds: TimeInterval, operation: @escaping @Sendable () async throws -> Value) {
        let early = lock.withLock { () -> Result<Value, Error>? in
            if let result { return result }
            self.continuation = continuation
            return nil
        }
        if let early { continuation.resume(with: early); return }
        let work = Task.detached { [self] in
            do {
                // A cancelled SDK/provider may ignore cancellation. Keep those operations
                // in the global budget until they really return; new callers wait within
                // their own deadline rather than spawning unlimited abandoned operations.
                while !SourceOperationBudget.shared.begin() {
                    try Task.checkCancellation()
                    try await Task.sleep(for: .milliseconds(10))
                }
                defer { SourceOperationBudget.shared.end() }
                try Task.checkCancellation()
                finish(.success(try await operation()))
            } catch { finish(.failure(error)) }
        }
        let timeout = Task.detached { [self] in
            do { try await Task.sleep(for: .seconds(max(0.001, min(seconds.isFinite ? seconds : 20, 120)))) }
            catch { return }
            finish(.failure(SourceLookupTimeout()))
        }
        let complete = lock.withLock { () -> Bool in
            guard result == nil else { return true }
            tasks = [work, timeout]
            return false
        }
        if complete { work.cancel(); timeout.cancel() }
    }
    func finish(_ value: Result<Value, Error>) {
        let finished = lock.withLock { () -> (CheckedContinuation<Value, Error>?, [Task<Void, Never>]) in
            guard result == nil else { return (nil, []) }
            result = value
            let current = continuation; continuation = nil
            let pending = tasks; tasks = []
            return (current, pending)
        }
        finished.1.forEach { $0.cancel() }
        finished.0?.resume(with: value)
    }
}

private final class SourceOperationBudget: @unchecked Sendable {
    static let shared = SourceOperationBudget()
    private let lock = NSLock()
    private var active = 0
    func begin() -> Bool {
        lock.withLock {
            guard active < 8 else { return false }
            active += 1
            return true
        }
    }
    func end() { lock.withLock { active -= 1 } }
}
