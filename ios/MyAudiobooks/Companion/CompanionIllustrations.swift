import SwiftUI

private struct CompanionThumbnail: View {
    let picture: CompanionIndex.Illustration
    let resources: CompanionResources
    let selected: Bool
    let size: CGFloat
    @State private var image: CGImage?
    @State private var failed = false

    var body: some View {
        Group {
            if let image {
                Image(decorative: image, scale: 1).resizable().scaledToFit()
            } else if failed {
                Image(systemName: "photo").foregroundStyle(.secondary)
            } else {
                ProgressView().controlSize(.small)
            }
        }
        .padding(4)
        .frame(maxWidth: .infinity, minHeight: size, maxHeight: size)
        .background(.quaternary, in: RoundedRectangle(cornerRadius: 8))
        .overlay {
            if selected { RoundedRectangle(cornerRadius: 8).strokeBorder(Color.accentColor, lineWidth: 2) }
        }
        .accessibilityHidden(true)
        .task(id: picture.id) {
            do {
                let value = try await resources.image(picture, maximum: size > 80 ? 450 : 192)
                if !Task.isCancelled { image = value }
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }
}

struct CompanionStrip: View {
    let index: CompanionIndex
    let resources: CompanionResources
    let chapter: Int
    let open: (CompanionIndex.Illustration) -> Void
    let overview: (CompanionIndex.Section) -> Void

    var body: some View {
        let nearby = index.nearby(chapter)
        let sections = Set(index.gallery.map { index.documents[$0.document].section })
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    if sections.contains(.front) {
                        Button("Front matter") { overview(.front) }
                            .buttonStyle(.bordered).controlSize(.large).font(.subheadline)
                    }
                    ForEach(nearby) { picture in
                        let selected = picture.chapter == chapter
                        Button { open(picture) } label: {
                            CompanionThumbnail(picture: picture, resources: resources, selected: selected, size: 64)
                                .frame(width: 64)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("\(picture.description), \(index.chapters[picture.chapter].title)")
                        .accessibilityAddTraits(selected ? [.isSelected] : [])
                        .accessibilityIdentifier("companion-nearby-\(picture.id)")
                        .id(picture.id)
                    }
                    if sections.contains(.end) {
                        Button("End matter") { overview(.end) }
                            .buttonStyle(.bordered).controlSize(.large).font(.subheadline)
                    }
                }.padding(.horizontal, 16).padding(.vertical, 8)
            }
            .onChange(of: chapter) {
                if let first = nearby.first { proxy.scrollTo(first.id, anchor: .leading) }
            }
        }
    }
}

struct CompanionOverview: View {
    let index: CompanionIndex
    let resources: CompanionResources
    let startAt: CompanionIndex.Section?
    let chapter: Int
    let open: (CompanionIndex.Illustration) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let groups = Dictionary(grouping: index.gallery) { index.documents[$0.document].section }
        NavigationStack {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 16) {
                        ForEach(CompanionIndex.Section.allCases, id: \.self) { section in
                            if let pictures = groups[section], !pictures.isEmpty {
                                Text(section.rawValue).font(.headline).accessibilityAddTraits(.isHeader).id(section)
                                LazyVGrid(columns: [GridItem(.adaptive(minimum: 106), spacing: 12)], spacing: 16) {
                                    ForEach(pictures) { picture in
                                        Button { open(picture) } label: {
                                            VStack(alignment: .leading, spacing: 6) {
                                                CompanionThumbnail(picture: picture, resources: resources, selected: picture.chapter == chapter, size: 128)
                                                Text(index.chapters[picture.chapter].title)
                                                    .font(.caption).lineLimit(2, reservesSpace: true)
                                            }
                                        }
                                        .buttonStyle(.plain)
                                        .accessibilityLabel("\(picture.description), \(index.chapters[picture.chapter].title)")
                                        .accessibilityAddTraits(picture.chapter == chapter ? [.isSelected] : [])
                                        .accessibilityIdentifier("companion-grid-\(picture.id)")
                                    }
                                }
                            }
                        }
                    }.padding(16)
                }
                .onAppear { if let startAt { proxy.scrollTo(startAt, anchor: .top) } }
            }
            .navigationTitle("Illustrations").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
        }
    }
}

struct CompanionGallery: View {
    let index: CompanionIndex
    let resources: CompanionResources
    let pictures: [CompanionIndex.Illustration]
    let show: (CompanionIndex.Illustration) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var position: Int

    init(index: CompanionIndex, resources: CompanionResources, selected: CompanionIndex.Illustration,
         show: @escaping (CompanionIndex.Illustration) -> Void) {
        self.index = index
        self.resources = resources
        self.show = show
        let items = index.gallery
        pictures = items
        _position = State(initialValue: items.firstIndex(where: { $0.id == selected.id }) ?? 0)
    }

    var body: some View {
        let picture = pictures[position]
        NavigationStack {
            VStack(spacing: 8) {
                CompanionPager(pictures: pictures, resources: resources, position: $position)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                if !picture.caption.isEmpty || !picture.alt.isEmpty {
                    Text(picture.description).font(.subheadline).multilineTextAlignment(.center)
                        .lineLimit(3).padding(.horizontal, 24)
                }
                HStack {
                    ListenerIconButton(symbol: "chevron.left", label: "Previous illustration") { position -= 1 }
                        .disabled(position == 0)
                    Spacer()
                    Button("Show in chapter", systemImage: "book") { show(picture) }
                        .buttonStyle(.bordered).controlSize(.large)
                        .accessibilityIdentifier("companion-show-in-chapter")
                    Spacer()
                    ListenerIconButton(symbol: "chevron.right", label: "Next illustration") { position += 1 }
                        .disabled(position + 1 == pictures.count)
                }.padding(.horizontal, 12)
            }
            .background(Color.black.ignoresSafeArea())
            .navigationTitle("\(position + 1) of \(pictures.count)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close illustration", systemImage: "xmark") { dismiss() }
                        .labelStyle(.iconOnly).accessibilityIdentifier("companion-image-close")
                }
            }
        }
        .preferredColorScheme(.dark)
    }
}
