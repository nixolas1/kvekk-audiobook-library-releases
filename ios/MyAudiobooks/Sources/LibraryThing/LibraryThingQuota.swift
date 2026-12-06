import Foundation
import Darwin

struct LibraryThingQuota {
    let file: URL
    func reserve(now: Date) throws {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        let descriptor = open(file.appendingPathExtension("lock").path, O_CREAT | O_RDWR, 0o600)
        guard descriptor >= 0 else { throw LibraryThingFailure.quota }
        defer { close(descriptor) }
        guard flock(descriptor, LOCK_EX | LOCK_NB) == 0 else { throw LibraryThingFailure.quota }
        defer { flock(descriptor, LOCK_UN) }
        let prior: [TimeInterval]
        if FileManager.default.fileExists(atPath: file.path) {
            do { let data = try Data(contentsOf: file); guard data.count <= 8192 else { throw LibraryThingFailure.quota }; prior = try JSONDecoder().decode([TimeInterval].self, from: data) }
            catch { throw LibraryThingFailure.quota }
        } else { prior = [] }
        let timestamp = now.timeIntervalSince1970, recent = prior.filter { $0 > timestamp - 86400 }
        guard prior.allSatisfy(\.isFinite), recent.count < 25, prior.max().map({ timestamp >= $0 + 1 }) ?? true else { throw LibraryThingFailure.quota }
        try JSONEncoder().encode(Array((recent + [timestamp]).suffix(25))).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
