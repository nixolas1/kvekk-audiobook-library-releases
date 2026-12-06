import Foundation

@MainActor enum LibraryRefreshCoordinator {
    struct Operation {
        let name: String
        let run: @MainActor () async throws -> Void
    }
    struct Result: Equatable {
        var failures: [String] = []
        var cancelled = false
    }
    /// Each complete source keeps its results even if another source fails.
    static func refresh(_ operations: [Operation]) async -> Result {
        var result = Result()
        for operation in operations {
            guard !Task.isCancelled else { result.cancelled = true; break }
            do {
                try await operation.run()
                try Task.checkCancellation()
            } catch is CancellationError { result.cancelled = true; break }
            catch { result.failures.append(operation.name + ": " + error.localizedDescription) }
        }
        return result
    }
}
