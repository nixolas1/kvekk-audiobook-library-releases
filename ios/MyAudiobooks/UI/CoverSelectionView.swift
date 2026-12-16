import SwiftUI
import PhotosUI
import UniformTypeIdentifiers

struct CoverSelectionView: View {
    let bookID: String
    let store: LibraryStore
    @Environment(SourceCatalog.self) private var catalog
    @Environment(\.userCovers) private var covers
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    @State private var photo: PhotosPickerItem?
    @State private var choosingFile = false
    @State private var busy = false
    @State private var error: String?
    @State private var results = CoverSearch.Result()
    @State private var retry = 0
    @State private var selected: CoverCandidate?
    @State private var selectionImage: BookArtworkImage?
    @State private var generation = UUID()
    private var book: LibraryBook? { store.books.first { $0.id == bookID } }
    private var canEdit: Bool { covers != nil && covers?.recoveryError == nil && book != nil && !busy }
    private var searchKey: [String] {
        let providers = catalog.enabledPackages.map { $0.id + $0.declarationHash }
        return providers + [catalog.topicMarketID, String(retry), bookID, book?.title ?? "", book?.author ?? "", book?.series ?? ""]
    }
    private var candidates: [CoverCandidate] {
        results.candidates.filter { $0.sourceID == "archive.org" || catalog.enabledIDs.contains($0.sourceID) }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if let book { Text(book.title).font(ListenerTypography.serif(22)) }
                    localActions.disabled(!canEdit)
                    if let recovery = covers?.recoveryError { Text(recovery).foregroundStyle(.red) }
                    else if book == nil { Text(UserCoverStore.Failure.missing.localizedDescription) }
                    else { searchResults }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(24)
            }
            .listenerPage().navigationTitle("Change cover").navigationBarTitleDisplayMode(.inline)
            .safeAreaInset(edge: .bottom) { selectionBar }
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(busy) } }
            .interactiveDismissDisabled(busy)
            .task(id: searchKey) {
                let token = UUID()
                generation = token
                selected = nil
                selectionImage = nil
                results = CoverSearch.Result()
                guard let book, covers?.recoveryError == nil else { return }
                await catalog.registry.ready()
                guard !Task.isCancelled, token == generation else { return }
                await CoverSearch.search(seed: book.sourceSeed, providers: CoverSearch.providers(catalog: catalog)) { update in
                    guard !Task.isCancelled, generation == token else { return }
                    results = update
                }
            }
            .fileImporter(isPresented: $choosingFile, allowedContentTypes: [.image]) { result in
                guard let book, canEdit else { return }
                switch result {
                case .failure(let failure):
                    if (failure as? CocoaError)?.code != .userCancelled { error = failure.localizedDescription }
                case .success(let url):
                    save(for: book, provider: "Files") {
                        let scoped = url.startAccessingSecurityScopedResource()
                        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                        return try await Task.detached(priority: .userInitiated) {
                            let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                            guard size > 0, size <= 20 * 1024 * 1024 else { throw UserCoverStore.Failure.invalid }
                            return try Data(contentsOf: url)
                        }.value
                    }
                }
            }
            .onChange(of: photo) { _, item in
                guard let item, let book, canEdit else { return }
                photo = nil
                save(for: book, provider: "Photos") {
                    guard let data = try await item.loadTransferable(type: Data.self) else { throw UserCoverStore.Failure.invalid }
                    return data
                }
            }
            .alert("Couldn’t change cover", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
                Button("OK", role: .cancel) { error = nil }
            } message: { Text(error ?? "") }
        }
    }

    private var localActions: some View {
        VStack(alignment: .leading, spacing: 4) {
            PhotosPicker(selection: $photo, matching: .images) {
                Label("Choose from Photos", systemImage: "photo").frame(minHeight: 44)
            }
            Button("Choose Image File", systemImage: "folder") { choosingFile = true }.frame(minHeight: 44)
            if let covers, covers.coverURL(bookID: bookID) != nil {
                if let provider = covers.provider(bookID: bookID) {
                    Text("Current cover from \(provider)").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                }
                Button("Use Original Cover") {
                    do {
                        try store.retainForIndependentAction(bookID: bookID)
                        try covers.remove(bookID: bookID)
                        dismiss()
                    } catch { self.error = error.localizedDescription }
                }.frame(minHeight: 44)
            }
        }
    }

    private var searchResults: some View {
        VStack(alignment: .leading, spacing: 12) {
            Divider()
            HStack {
                Text("Matching covers").font(ListenerTypography.serif(20))
                Spacer()
                if !results.searching {
                    Button("Search again", systemImage: "arrow.clockwise") { retry += 1 }
                        .labelStyle(.iconOnly).frame(width: 44, height: 44).disabled(busy)
                }
            }
            Text("From your enabled sources and Internet Archive").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            if results.searching {
                ProgressView(value: Double(results.completed), total: Double(results.total)).accessibilityLabel("Finding covers")
            }
            if !results.unavailable.isEmpty {
                Text("Couldn’t reach " + results.unavailable.joined(separator: ", ")).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
            if candidates.isEmpty && !results.searching && results.total > 0 {
                Text(results.unavailable.isEmpty ? "No matching covers" : "No covers available").font(.subheadline)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 130), spacing: 12)], spacing: 16) {
                ForEach(candidates) { candidate in
                    CoverChoice(candidate: candidate, selected: candidate == selected) { image in
                        selected = candidate
                        selectionImage = image
                    }
                }
            }.id(retry).disabled(!canEdit)
        }
    }

    @ViewBuilder private var selectionBar: some View {
        if busy {
            ProgressView("Saving cover…").frame(maxWidth: .infinity).padding().background(.bar)
        } else if let book, let selected, let selectionImage, candidates.contains(selected) {
            VStack(spacing: 8) {
                if let page = selected.page {
                    Link(destination: page) {
                        Label("View on \(selected.provider)", systemImage: "arrow.up.right.square").frame(minHeight: 44)
                    }
                }
                Button {
                    save(for: book, provider: selected.provider, candidate: selected) {
                        try await Task.detached(priority: .userInitiated) {
                            guard let data = selectionImage.image.pngData() else { throw UserCoverStore.Failure.invalid }
                            return data
                        }.value
                    }
                } label: {
                    Text("Use cover").frame(maxWidth: .infinity, minHeight: 44)
                }.listenerProminent().disabled(!canEdit)
            }.padding(.horizontal, 24).padding(.vertical, 8).background(.bar)
        }
    }

    @MainActor private func save(for target: LibraryBook, provider: String, candidate: CoverCandidate? = nil,
                                 load: @escaping @MainActor () async throws -> Data) {
        guard canEdit, let covers else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                let data = try await load()
                try await covers.replace(data: data, bookID: bookID, provider: provider) {
                    guard target === book else { return false }
                    if let candidate, !candidates.contains(candidate) { throw UserCoverStore.Failure.superseded }
                    try store.retainForIndependentAction(bookID: bookID)
                    return true
                }
                dismiss()
            } catch { self.error = error.localizedDescription }
        }
    }
}

private struct CoverChoice: View {
    let candidate: CoverCandidate
    let selected: Bool
    let choose: (BookArtworkImage) -> Void
    @Environment(\.listenerPalette) private var palette
    @State private var image: BookArtworkImage?
    @State private var failed = false

    var body: some View {
        Button { if let image { choose(image) } } label: {
            VStack(spacing: 6) {
                ZStack {
                    if let image { Image(uiImage: image.image).resizable().scaledToFit() }
                    else if failed { Label("Unavailable", systemImage: "photo.badge.exclamationmark").font(.footnote) }
                    else { ProgressView() }
                }.frame(maxWidth: .infinity).frame(height: 154)
                    .overlay { if selected { RoundedRectangle(cornerRadius: 8).strokeBorder(palette.primary, lineWidth: 3) } }
                HStack(spacing: 4) {
                    if selected { Image(systemName: "checkmark.circle.fill").foregroundStyle(palette.primary) }
                    Text(candidate.provider).font(.subheadline.weight(.medium))
                }
                if candidate.exactEdition { Text("Matching ISBN").font(.caption).foregroundStyle(palette.onSurfaceVariant) }
            }.contentShape(Rectangle())
        }
        .buttonStyle(.plain).disabled(image == nil)
        .accessibilityLabel([candidate.title, candidate.author, candidate.provider, failed ? "Unavailable" : ""].filter { !$0.isEmpty }.joined(separator: ", "))
        .accessibilityAddTraits(selected ? .isSelected : [])
        .task(id: candidate.image) {
            do {
                let result = try await BookArtworkLoader.shared.image(for: candidate.image)
                try Task.checkCancellation()
                image = result
            } catch { if !Task.isCancelled { failed = true } }
        }
    }
}
