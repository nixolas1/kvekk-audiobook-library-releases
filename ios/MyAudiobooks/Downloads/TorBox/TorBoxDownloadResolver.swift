import Foundation

@MainActor enum TorBoxDownloadResolver {
    static func plan(job: DownloadJob, account: TorBoxAccountService,
                     sleep: @Sendable () async throws -> Void = { try await Task.sleep(for: .seconds(3)) }) async throws -> DownloadPlan {
        guard job.acquisitionProvider == "torbox", let reference = job.torBoxAcquisition else { throw TorBoxError.malformedResponse }
        try reference.validateStructure()
        for _ in 0..<2000 {
            try Task.checkCancellation()
            let status = try await account.status(reference: reference.remote)
            if !status.files.isEmpty { try reference.validate(status: status) }
            if status.ready {
                var files: [DownloadFile] = [], hosts = Set<String>()
                for selected in reference.selected {
                    try Task.checkCancellation()
                    let link = try await account.download(reference: reference.remote, fileID: selected.id)
                    try Task.checkCancellation()
                    guard let host = link.url.host?.lowercased() else { throw TorBoxError.unsafeAddress }
                    hosts.insert(host)
                    files.append(DownloadFile(url: link.url, filename: selected.sourcePath.split(separator: "/").last.map(String.init) ?? "audio",
                        title: selected.sourcePath, expectedBytes: selected.expectedBytes, stableIdentity: try reference.stableIdentity(for: selected),
                        redirectPolicy: .torBox(link.secret)))
                }
                return DownloadPlan(files: files, allowedHosts: hosts)
            }
            try await sleep()
        }
        throw TorBoxError.network
    }
}
