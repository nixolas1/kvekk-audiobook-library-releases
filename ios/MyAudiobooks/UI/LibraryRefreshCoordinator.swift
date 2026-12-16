import Foundation

@MainActor enum LibraryRefreshCoordinator {
    enum Step: Equatable {
        case folder(String), audible, serverProgress
    }
    enum Plan: Equatable {
        case chooseFolder, connectServer, syncServerLibrary, refresh([Step])
    }
    /// The first bookmark is the folder selected in Storage and Display. Other
    /// saved folders remain eligible for an ordinary, unfiltered library refresh.
    static func plan(status: String, folderIDs: [String], audibleConnected: Bool, serverConnected: Bool) -> Plan {
        if status == "cloud" { return serverConnected ? .syncServerLibrary : .connectServer }
        if status == "downloaded" {
            guard let selected = folderIDs.first else { return .chooseFolder }
            return .refresh([.folder(selected)])
        }
        var steps = folderIDs.map(Step.folder)
        if audibleConnected { steps.append(.audible) }
        if serverConnected { steps.append(.serverProgress) }
        return .refresh(steps)
    }
    struct Operation {
        let name: String
        let run: @MainActor () async throws -> Void
    }
    struct Result: Equatable {
        var failures: [String] = []
        var cancelled = false
        var completed = 0
        var message: String? {
            if cancelled { return nil }
            if !failures.isEmpty { return failures.joined(separator: "\n") }
            return completed == 0 ? "No connected libraries or audiobook folder to refresh." : "Library refreshed."
        }
    }
    /// Each complete source keeps its results even if another source fails.
    static func refresh(_ operations: [Operation], isCurrent: () -> Bool = { true }) async -> Result {
        var result = Result()
        for operation in operations {
            guard !Task.isCancelled, isCurrent() else { result.cancelled = true; break }
            do {
                try await operation.run()
                try Task.checkCancellation()
                result.completed += 1
            } catch is CancellationError { result.cancelled = true; break }
            catch { result.failures.append(operation.name + ": " + error.localizedDescription) }
        }
        if Task.isCancelled || !isCurrent() { result.cancelled = true }
        return result
    }

    /// Ordinary refresh exchanges progress for existing mappings. Only a cloud
    /// refresh may enumerate and import the selected server library.
    static func syncServer(_ service: AudiobookshelfService, scope: AudiobookshelfScope, importLibrary: Bool,
                           currentBookID: @MainActor () -> String?) async throws {
        func check() throws {
            try Task.checkCancellation()
            guard service.scope == scope else { throw CancellationError() }
        }
        try check()
        guard !service.busy, service.progressOutbox?.syncing != true else { throw AudiobookshelfError.busy }
        let progress = service.progressOutbox
        if !importLibrary, progress == nil { throw AudiobookshelfError.notConnected }
        await progress?.sync(activeBookID: currentBookID())
        try check()
        if importLibrary {
            guard !service.busy else { throw AudiobookshelfError.busy }
            await service.syncLibrary(activeBookID: currentBookID(), currentBookID: currentBookID)
            try check()
            if let error = service.error { throw SourceError.invalid(error) }
        } else {
            await progress?.refreshIdle(activeBookID: currentBookID(), currentBookID: currentBookID)
            try check()
        }
        if let error = progress?.error { throw SourceError.invalid(error) }
    }
}
