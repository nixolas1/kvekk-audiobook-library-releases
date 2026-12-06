import Foundation
import Observation

/// Serializes user-driven source requests, including transports that ignore cancellation.
@MainActor @Observable final class SourceRequestLifecycle {
    private(set) var busy = false
    private var generation = UUID()
    private var task: Task<Void, Never>?

    func cancel() {
        generation = UUID()
        task?.cancel()
        task = nil
        busy = false
    }

    func start<Value>(operation: @escaping @MainActor () async throws -> Value,
                      receive: @escaping @MainActor (Result<Value, Error>) -> Void) {
        cancel()
        let token = generation
        busy = true
        task = Task { @MainActor in
            let result: Result<Value, Error>
            do { result = .success(try await operation()) }
            catch { result = .failure(error) }
            guard !Task.isCancelled, generation == token else { return }
            busy = false
            task = nil
            receive(result)
        }
    }
}
