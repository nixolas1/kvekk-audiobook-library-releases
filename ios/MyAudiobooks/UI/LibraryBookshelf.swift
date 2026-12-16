import SwiftUI
import CoreTransferable
import UniformTypeIdentifiers

struct LibraryListShelf: Identifiable, Equatable {
    let list: LibraryList
    var bookIDs: [String]
    var id: String { list.id }

    static func make(ordered: [String], visible: Set<String>, index: LibraryListInventory,
                     aliases: [String: String], editing: Bool) -> [Self] {
        let lists = index.lists + [.unfiled]
        let lookup = Dictionary(uniqueKeysWithValues: lists.map { ($0.id, $0) })
        let rows = LibraryListLayout.mergedOrder(saved: index.layout.rows, all: lists.map(\.id), visible: [])
        var groups: [String: [String]] = [:]
        for book in ordered {
            let filed = index.ids(for: book, aliases: aliases)
            if filed.isEmpty { groups[LibraryList.unfiled.id, default: []].append(book) }
            for id in filed { groups[id, default: []].append(book) }
        }
        return rows.compactMap { id in
            guard let list = lookup[id], index.layout.selection == nil || index.layout.selection == id else { return nil }
            let order = LibraryListLayout.mergedOrder(saved: index.layout.books[id] ?? [], all: groups[id] ?? [], visible: [])
            let shown = order.filter(visible.contains)
            guard !shown.isEmpty || editing else { return nil }
            return Self(list: list, bookIDs: shown)
        }
    }

    static func moving(_ id: String, before target: String?, in order: [String]) -> [String] {
        guard order.contains(id), id != target else { return order }
        var updated = order.filter { $0 != id }
        let position = target.flatMap { updated.firstIndex(of: $0) } ?? updated.endIndex
        updated.insert(id, at: position)
        return updated
    }
}

private struct LibraryShelfDrag: Transferable, Codable, Sendable {
    let board: UUID
    let shelf: String
    let book: String?

    static var transferRepresentation: some TransferRepresentation {
        CodableRepresentation(contentType: .json).visibility(.ownProcess)
    }
}

private struct LibraryShelfDrop: ViewModifier {
    let vertical: Bool
    let action: (LibraryShelfDrag) -> Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.listenerPalette) private var palette
    @State private var targeted = false

    func body(content: Content) -> some View {
        content
            .padding(.leading, targeted && !vertical ? 28 : 0)
            .padding(.top, targeted && vertical ? 12 : 0)
            .overlay(alignment: vertical ? .top : .leading) {
                if targeted {
                    Capsule().fill(palette.primary)
                        .frame(width: vertical ? nil : 4, height: vertical ? 4 : nil)
                        .accessibilityHidden(true)
                }
            }
            .contentShape(Rectangle())
            .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: targeted)
            .dropDestination(for: LibraryShelfDrag.self, action: { items, _ in
                targeted = false
                guard items.count == 1, let item = items.first else { return false }
                return action(item)
            }, isTargeted: { targeted = $0 })
    }
}

struct LibraryBookshelf<Options: View>: View {
    let store: LibraryStore
    let shown: [LibraryBook]
    let editing: Bool
    let cloudIDs: Set<String>
    @ViewBuilder let options: (LibraryBook) -> Options
    @Environment(\.listenerOpenBook) private var openBook
    @Environment(\.listenerPalette) private var palette
    @State private var board = UUID()
    @State private var creating = false

    var body: some View {
        let lookup = Dictionary(uniqueKeysWithValues: shown.map { ($0.id, $0) })
        let rows = LibraryListShelf.make(ordered: store.books.map(\.id), visible: Set(lookup.keys),
            index: store.listInventory, aliases: store.listAliases, editing: editing)
        let order = rows.map(\.id)
        ForEach(rows) { row in
            VStack(alignment: .leading, spacing: 8) {
                heading(row, order: order)
                ScrollView(.horizontal) {
                    LazyHStack(alignment: .bottom, spacing: 12) {
                        ForEach(row.bookIDs, id: \.self) { id in
                            if let book = lookup[id] { tile(book, row: row) }
                        }
                        if editing {
                            Label(row.bookIDs.isEmpty ? "Drop a book here" : "Move to end", systemImage: "arrow.down.to.line")
                                .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                                .frame(minWidth: row.bookIDs.isEmpty ? 220 : 108, minHeight: 136)
                                .modifier(LibraryShelfDrop(vertical: false) { drop($0, to: row, before: nil) })
                        }
                    }.padding(.horizontal, 24)
                }
                .scrollIndicators(.hidden)
                .padding(.bottom, 8)
                .background(alignment: .bottom) {
                    RoundedRectangle(cornerRadius: 2).fill(palette.onSurfaceVariant.opacity(0.24))
                        .frame(height: 8).overlay(alignment: .top) { Rectangle().fill(palette.outlineVariant).frame(height: 1) }
                        .padding(.horizontal, 12).accessibilityHidden(true)
                }
            }.padding(.bottom, 16)
        }
        if store.selectedLibraryListID == nil, !editing {
            Button("New list", systemImage: "plus") { creating = true }
                .frame(maxWidth: .infinity, minHeight: 48)
                .sheet(isPresented: $creating) { LibraryListNameEditor { name in _ = try store.createLibraryList(name: name) } }
        }
    }

    @ViewBuilder private func heading(_ row: LibraryListShelf, order: [String]) -> some View {
        let header = HStack(spacing: 8) {
            Text(row.list.name).font(.title3.weight(.semibold)).frame(maxWidth: .infinity, alignment: .leading)
            Text(row.bookIDs.count == 1 ? "1 book" : "\(row.bookIDs.count) books").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            if editing, order.count > 1 {
                Image(systemName: "line.3.horizontal").frame(width: 48, height: 48).contentShape(Rectangle())
                    .draggable(LibraryShelfDrag(board: board, shelf: row.id, book: nil))
                    .accessibilityLabel("Move \(row.list.name)")
                    .accessibilityAction(named: "Move up") { shift(row.id, by: -1, in: order, shelf: nil) }
                    .accessibilityAction(named: "Move down") { shift(row.id, by: 1, in: order, shelf: nil) }
            }
        }.frame(minHeight: 44).padding(.horizontal, 24)
        if editing {
            header.modifier(LibraryShelfDrop(vertical: true) { payload in
                guard payload.board == board else { return false }
                if payload.book != nil { return drop(payload, to: row, before: row.bookIDs.first) }
                guard let from = order.firstIndex(of: payload.shelf), let to = order.firstIndex(of: row.id) else { return false }
                var updated = order
                let moved = updated.remove(at: from)
                updated.insert(moved, at: to)
                return save { try store.orderLibraryShelves(updated) }
            })
        } else { header }
    }

    @ViewBuilder private func tile(_ book: LibraryBook, row: LibraryListShelf) -> some View {
        let cover = BookArtwork(title: book.title, coverURL: store.libraryCoverURL(book), sourceID: book.sourceID,
                                bookID: book.id, preservesAspect: true)
            .frame(width: 96, height: 136, alignment: .bottom)
            .overlay(alignment: .topLeading) {
                if cloudIDs.contains(book.id) { LibraryCloudBadge() }
            }
        if editing {
            VStack(spacing: 4) {
                Menu {
                    Button("Move left", systemImage: "arrow.left") { shift(book.id, by: -1, in: row.bookIDs, shelf: row.id) }
                        .disabled(row.bookIDs.first == book.id)
                    Button("Move right", systemImage: "arrow.right") { shift(book.id, by: 1, in: row.bookIDs, shelf: row.id) }
                        .disabled(row.bookIDs.last == book.id)
                    Menu("Move to list", systemImage: "folder") {
                        ForEach((store.libraryLists + [.unfiled]).filter { $0.id != row.id }) { destination in
                            Button(destination.name) {
                                _ = save { try store.moveLibraryBook(book.id, from: row.id, to: destination.id) }
                            }
                        }
                    }
                } label: { Image(systemName: "ellipsis").frame(width: 48, height: 44).contentShape(Rectangle()) }
                    .accessibilityLabel("Arrange \(book.title)")
                    .accessibilityValue(row.list.name)
                ZStack { cover }
                    .contentShape(Rectangle())
                    .draggable(LibraryShelfDrag(board: board, shelf: row.id, book: book.id))
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Move \(book.title)").accessibilityValue(row.list.name)
            }
            .modifier(LibraryShelfDrop(vertical: false) { drop($0, to: row, before: book.id) })
        } else {
            Button { openBook(book) } label: { cover.contentShape(Rectangle()) }
                .buttonStyle(.plain).accessibilityLabel("Open \(book.title)")
                .accessibilityValue(cloudIDs.contains(book.id) ? "In cloud" : "")
                .contextMenu { options(book) }
        }
    }

    private func drop(_ item: LibraryShelfDrag, to row: LibraryListShelf, before target: String?) -> Bool {
        guard editing, item.board == board, let book = item.book else { return false }
        return save {
            if item.shelf == row.id {
                let order = LibraryListShelf.moving(book, before: target, in: row.bookIDs)
                try store.orderLibraryBooks(order, in: row.id)
            } else {
                try store.moveLibraryBook(book, from: item.shelf, to: row.id, before: target)
            }
        }
    }

    private func shift(_ id: String, by offset: Int, in order: [String], shelf: String?) {
        guard let i = order.firstIndex(of: id), order.indices.contains(i + offset) else { return }
        var updated = order
        updated.swapAt(i, i + offset)
        _ = save {
            if let shelf { try store.orderLibraryBooks(updated, in: shelf) }
            else { try store.orderLibraryShelves(updated) }
        }
    }

    private func save(_ operation: () throws -> Void) -> Bool {
        do { try operation(); return true }
        catch { store.errorMessage = error.localizedDescription; return false }
    }
}

struct LibraryCloudBadge: View {
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        Image(systemName: "cloud").font(.footnote).padding(6)
            .background(palette.surfaceContainerHigh, in: Circle()).padding(4)
            .accessibilityLabel("In cloud")
    }
}
