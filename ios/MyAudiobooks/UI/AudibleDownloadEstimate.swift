import SwiftUI

/// One compact preflight state beside the selected owned recording's download action.
struct AudibleDownloadEstimate: View {
    let asin: String
    let marketID: String
    let account: AudibleAccountService
    @Environment(\.listenerPalette) private var palette
    private struct Request: Equatable { let account: UUID; let market: String; let asin: String; let retry: Int }
    private enum EstimateState { case checking, known(Int64), unknown }
    @State private var retry = 0
    @State private var completed: Request?
    @State private var state = EstimateState.checking
    private var request: Request { Request(account: account.downloadInfoScope, market: marketID, asin: asin, retry: retry) }
    #if DEBUG
    /// Presentation-only fixture, restricted to a disposable QA library and explicit launch flag.
    static let previewMode: String? = {
        let arguments = ProcessInfo.processInfo.arguments
        guard let library = arguments.firstIndex(of: "-qa-library"), arguments.indices.contains(library + 1), UUID(uuidString: arguments[library + 1]) != nil,
              let flag = arguments.firstIndex(of: "-audible-estimate-preview"), arguments.indices.contains(flag + 1),
              ["known", "unknown", "retry"].contains(arguments[flag + 1]) else { return nil }
        return arguments[flag + 1]
    }()
    #endif
    var body: some View {
        let key = request
        HStack(spacing: 8) {
            switch completed == key ? state : .checking {
            case .checking:
                ProgressView().controlSize(.small).accessibilityHidden(true)
                Text("Checking download size…")
            case .known(let bytes):
                Text("Estimated Audible download: " + ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file))
            case .unknown:
                Text("Download size unavailable")
                Button("Retry") { retry += 1 }.foregroundStyle(palette.primary).frame(minWidth: 44, minHeight: 44).accessibilityLabel("Retry Audible size estimate")
            }
        }.font(.caption).foregroundStyle(.secondary)
            .task(id: key) {
                #if DEBUG
                if let mode = Self.previewMode {
                    guard !Task.isCancelled else { return }
                    state = mode == "known" || (mode == "retry" && key.retry > 0) ? .known(123456789) : .unknown
                    completed = key
                    return
                }
                #endif
                do {
                    let info = try await account.downloadInfo(asin: key.asin, marketID: key.market, refresh: key.retry > 0)
                    guard !Task.isCancelled, account.downloadInfoScope == key.account else { return }
                    state = info.estimatedSourceBytes.map(EstimateState.known) ?? .unknown; completed = key
                } catch {
                    guard !Task.isCancelled, account.downloadInfoScope == key.account else { return }
                    state = .unknown; completed = key
                }
            }
    }
}
