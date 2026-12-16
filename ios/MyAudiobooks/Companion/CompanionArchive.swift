import Foundation
import zlib

enum CompanionError: LocalizedError, Equatable {
    case invalidBook, tooLarge, unsafe, notFound, unreachable, checksum, transfer, unavailable, storage

    var errorDescription: String? {
        switch self {
        case .invalidBook: "This edition isn’t a readable EPUB. Try another edition or import a DRM-free EPUB."
        case .tooLarge: "This book exceeds the reader’s size or complexity limits."
        case .unsafe: "This edition contains an unsafe resource or link."
        case .notFound: "No matching EPUB turned up for this title and author."
        case .unreachable: "Library Genesis didn’t return a usable response. Check your connection or try again later."
        case .checksum: "The downloaded file doesn’t match the selected edition."
        case .transfer: "The EPUB download was interrupted. Try again to resume."
        case .unavailable: "The saved EPUB is unavailable. Import the book again or search for another edition."
        case .storage: "Kvekk couldn’t save this book. Check the available space on your iPhone."
        }
    }
}

/// Archive names never become filesystem paths. Resolve references exactly once, relative to
/// the referring document, even when the OPF is nested more deeply than its resources.
enum CompanionPath {
    static func valid(_ path: String) -> Bool {
        !path.isEmpty && path.utf8.count <= 1024 && !path.contains("\\") && !path.contains(":") &&
        !path.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) &&
        path.split(separator: "/", omittingEmptySubsequences: false).allSatisfy { !$0.isEmpty && $0 != "." && $0 != ".." }
    }

    static func resolve(_ reference: String, from base: String) -> String? {
        guard reference.utf8.count <= 4096 else { return nil }
        let raw = reference.prefix { $0 != "#" && $0 != "?" }
        guard let decoded = String(raw).removingPercentEncoding, !decoded.hasPrefix("/") else { return nil }
        if decoded.isEmpty { return valid(base) ? base : nil }
        var parts = base.split(separator: "/").dropLast().map(String.init)
        for part in decoded.split(separator: "/") {
            switch part {
            case ".": continue
            case "..":
                guard !parts.isEmpty else { return nil }
                parts.removeLast()
            default: parts.append(String(part))
            }
        }
        let result = parts.joined(separator: "/")
        return valid(result) ? result : nil
    }

    static func fragment(_ reference: String) -> String? {
        guard let hash = reference.firstIndex(of: "#"),
              let value = String(reference[reference.index(after: hash)...]).removingPercentEncoding,
              !value.isEmpty, value.utf8.count <= 1024 else { return nil }
        return value
    }
}

/// Read-only ZIP32. The system zlib decoder handles raw DEFLATE. No archive member is
/// extracted to disk or passed to WebKit by name, and all offsets are checked before use.
struct CompanionArchive: Sendable {
    static let fileLimit = 256 * 1024 * 1024
    static let imageLimit = 40 * 1024 * 1024
    static let documentLimit = 5 * 1024 * 1024

    private struct Entry: Sendable {
        let range: Range<Int>
        let size: Int
        let method: Int
        let checksum: UInt32
    }
    private let bytes: Data
    private let entries: [String: Entry]
    private let names: [String: String]

    init(url: URL) throws {
        let values = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isSymbolicLinkKey])
        guard url.isFileURL, values.isRegularFile == true, values.isSymbolicLink != true,
              let size = values.fileSize, size <= Self.fileLimit else { throw CompanionError.tooLarge }
        try self.init(data: Data(contentsOf: url, options: .mappedIfSafe))
    }

    init(data: Data) throws {
        guard data.count <= Self.fileLimit else { throw CompanionError.tooLarge }
        let file = data.startIndex == 0 ? data : Data(data)
        guard file.count >= 22, file.u32(0) == 0x04034b50 else { throw CompanionError.invalidBook }
        let search = stride(from: file.count - 22, through: max(0, file.count - 65557), by: -1)
        guard let end = search.first(where: { file.u32($0) == 0x06054b50 && $0 + 22 + file.u16($0 + 20) == file.count }),
              file.u32(end + 4) == 0, file.u16(end + 8) == file.u16(end + 10) else { throw CompanionError.invalidBook }
        let count = file.u16(end + 10)
        var offset = file.u32(end + 16)
        let directory = offset
        guard (1...8192).contains(count), directory + file.u32(end + 12) == end else { throw CompanionError.invalidBook }

        var records = [String: Entry](), canonical = [String: String]()
        var spans = [Range<Int>]()
        var expanded = 0
        for _ in 0..<count {
            try Task.checkCancellation()
            guard offset + 46 <= end, file.u32(offset) == 0x02014b50 else { throw CompanionError.invalidBook }
            let flags = file.u16(offset + 8), method = file.u16(offset + 10)
            let compressed = file.u32(offset + 20), size = file.u32(offset + 24)
            let nameSize = file.u16(offset + 28), local = file.u32(offset + 42)
            let nameStart = offset + 46, nameEnd = nameStart + nameSize
            let next = nameEnd + file.u16(offset + 30) + file.u16(offset + 32)
            let unixKind = file.u16(offset + 40) & 0xf000
            guard next <= end, (1...1024).contains(nameSize), file.u16(offset + 34) == 0,
                  flags & 0x2041 == 0, method == 0 || method == 8,
                  unixKind != 0xa000, let name = String(data: file[nameStart..<nameEnd], encoding: .utf8),
                  CompanionPath.valid(name.hasSuffix("/") ? String(name.dropLast()) : name)
            else { throw CompanionError.unsafe }
            guard local + 30 <= directory, file.u32(local) == 0x04034b50,
                  file.u16(local + 6) == flags, file.u16(local + 8) == method,
                  file.u16(local + 26) == nameSize else { throw CompanionError.invalidBook }
            if flags & 8 == 0 {
                guard file.u32(local + 14) == file.u32(offset + 16), file.u32(local + 18) == compressed,
                      file.u32(local + 22) == size else { throw CompanionError.invalidBook }
            }
            let start = local + 30 + nameSize + file.u16(local + 28)
            let finish = start + compressed
            guard finish <= directory, file[(local + 30)..<(local + 30 + nameSize)] == file[nameStart..<nameEnd],
                  method != 0 || size == compressed else { throw CompanionError.invalidBook }
            expanded += size
            guard size <= Self.imageLimit, expanded <= 512 * 1024 * 1024 else { throw CompanionError.tooLarge }
            spans.append(local..<finish)
            if !name.hasSuffix("/") {
                let key = name.lowercased()
                guard canonical[key] == nil else { throw CompanionError.unsafe }
                canonical[key] = name
                records[name] = Entry(range: start..<finish, size: size, method: method, checksum: UInt32(file.u32(offset + 16)))
            }
            offset = next
        }
        guard offset == end else { throw CompanionError.invalidBook }
        spans.sort { $0.lowerBound < $1.lowerBound }
        for (first, second) in zip(spans, spans.dropFirst()) where first.overlaps(second) { throw CompanionError.unsafe }
        entries = records
        names = canonical
        bytes = file
    }

    func canonical(_ path: String) -> String? { names[path.lowercased()] }
    func length(_ path: String) -> Int? { entries[path]?.size }

    func read(_ path: String, limit: Int = Self.documentLimit) throws -> Data {
        try Task.checkCancellation()
        guard let entry = entries[path] else { throw CompanionError.invalidBook }
        guard entry.size <= limit else { throw CompanionError.tooLarge }
        let result: Data
        if entry.method == 0 {
            result = bytes.subdata(in: entry.range)
        } else {
            // One spare byte detects a stream whose declared size understates its output.
            var buffer = Data(count: entry.size + 1)
            try bytes.withUnsafeBytes { (input: UnsafeRawBufferPointer) in
                try buffer.withUnsafeMutableBytes { (output: UnsafeMutableRawBufferPointer) in
                    var stream = z_stream()
                    guard inflateInit2_(&stream, -MAX_WBITS, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK
                    else { throw CompanionError.invalidBook }
                    defer { inflateEnd(&stream) }
                    stream.next_in = UnsafeMutablePointer(mutating: input.bindMemory(to: UInt8.self).baseAddress?.advanced(by: entry.range.lowerBound))
                    stream.avail_in = uInt(entry.range.count)
                    stream.next_out = output.bindMemory(to: UInt8.self).baseAddress
                    stream.avail_out = uInt(output.count)
                    guard inflate(&stream, Z_FINISH) == Z_STREAM_END, stream.avail_in == 0,
                          stream.total_out == entry.size else { throw CompanionError.invalidBook }
                }
            }
            buffer.removeLast()
            result = buffer
        }
        let checksum = result.withUnsafeBytes { raw in
            crc32(0, raw.bindMemory(to: UInt8.self).baseAddress, uInt(raw.count))
        }
        guard UInt32(truncatingIfNeeded: checksum) == entry.checksum else { throw CompanionError.invalidBook }
        return result
    }
}

private extension Data {
    func u16(_ offset: Int) -> Int { Int(self[offset]) | (Int(self[offset + 1]) << 8) }
    func u32(_ offset: Int) -> Int { u16(offset) | (u16(offset + 2) << 16) }
}
