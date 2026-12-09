import Foundation
import os

/// Everything waiting to sync, each list in the order it happened.
public struct QueueContents: Codable, Sendable, Equatable {
    public var events: [PresenceEvent]
    public var entries: [EntryRecord]
    public var replies: [ReplyRecord]

    public static let empty = QueueContents(events: [], entries: [], replies: [])

    public init(events: [PresenceEvent], entries: [EntryRecord], replies: [ReplyRecord]) {
        self.events = events
        self.entries = entries
        self.replies = replies
    }

    /// Total number of queued items.
    public var count: Int { events.count + entries.count + replies.count }

    public var isEmpty: Bool { count == 0 }
}

/// Why the queue file could not be read or written.
public enum OfflineQueueError: Error {
    /// The queue file exists but could not be read or parsed.
    case unreadable(path: String, underlying: any Error)

    /// The queue file could not be written.
    case unwritable(path: String, underlying: any Error)
}

/// Persists the queue between launches.
public protocol QueueStoring: Sendable {
    /// Returns the saved queue, or `.empty` when none was saved yet. Throws
    /// `OfflineQueueError.unreadable` for a damaged file.
    func load() throws -> QueueContents

    /// Replaces the saved queue. Throws `OfflineQueueError.unwritable`.
    func save(_ contents: QueueContents) throws
}

/// Stores the queue at `~/Library/Application Support/Heed/offline-queue.json`
/// with user-only permissions. The file is created `0600` before any data is
/// written and swapped in with an atomic rename, so it is never readable by
/// others, even briefly.
public struct FileQueueStore: QueueStoring {
    private let path: String

    /// Creates a store for the default location, or a custom one for tests.
    public init(path: String = NSHomeDirectory() + "/Library/Application Support/Heed/offline-queue.json") {
        self.path = path
    }

    public func load() throws -> QueueContents {
        guard FileManager.default.fileExists(atPath: path) else { return .empty }
        do {
            let data = try Data(contentsOf: URL(fileURLWithPath: path))
            return try JSONDecoder().decode(QueueContents.self, from: data)
        } catch {
            throw OfflineQueueError.unreadable(path: path, underlying: error)
        }
    }

    public func save(_ contents: QueueContents) throws {
        let url = URL(fileURLWithPath: path)
        let temporary = path + ".tmp"
        do {
            try FileManager.default.createDirectory(
                at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            let data = try JSONEncoder().encode(contents)
            guard FileManager.default.createFile(
                atPath: temporary, contents: data, attributes: [.posixPermissions: 0o600]) else {
                throw CocoaError(.fileWriteUnknown)
            }
            // Re-assert the mode: createFile keeps the permissions of a
            // leftover temp file from an interrupted earlier save.
            try FileManager.default.setAttributes(
                [.posixPermissions: 0o600], ofItemAtPath: temporary)
            guard rename(temporary, path) == 0 else {
                throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO)
            }
        } catch {
            throw OfflineQueueError.unwritable(path: path, underlying: error)
        }
    }
}

/// The durable local queue of presence events, entries, and replies. Every
/// mutation is written to the store before it is visible, so a crash never
/// loses an acknowledged item. Appending an id that is already queued is a
/// no-op, so retries stay unique.
public actor OfflineQueue {
    private let store: any QueueStoring
    private var current: QueueContents
    private let logger = Logger(subsystem: HeedDefaults.logSubsystem, category: "queue")

    /// Opens the queue from `store`. A damaged file is logged and treated as
    /// empty (the next save replaces it) rather than blocking the agent.
    public init(store: any QueueStoring) {
        self.store = store
        do {
            current = try store.load()
        } catch {
            Logger(subsystem: HeedDefaults.logSubsystem, category: "queue")
                .error("offline queue unreadable, starting empty: \(error.localizedDescription, privacy: .public)")
            current = .empty
        }
    }

    /// A copy of everything currently queued.
    public var contents: QueueContents { current }

    /// Queues events in the order given. Throws `OfflineQueueError`.
    public func append(events: [PresenceEvent]) throws {
        var next = current
        let known = Set(next.events.map(\.id))
        next.events += events.filter { !known.contains($0.id) }
        try commit(next)
    }

    /// Queues one entry. Throws `OfflineQueueError`.
    public func append(entry: EntryRecord) throws {
        guard !current.entries.contains(where: { $0.id == entry.id }) else { return }
        var next = current
        next.entries.append(entry)
        try commit(next)
    }

    /// Queues one reply. Throws `OfflineQueueError`.
    public func append(reply: ReplyRecord) throws {
        guard !current.replies.contains(where: { $0.id == reply.id }) else { return }
        var next = current
        next.replies.append(reply)
        try commit(next)
    }

    /// Removes delivered (or permanently rejected) items by id. Throws
    /// `OfflineQueueError`.
    public func remove(eventIDs: Set<String> = [], entryIDs: Set<String> = [],
                       replyIDs: Set<String> = []) throws {
        var next = current
        next.events.removeAll { eventIDs.contains($0.id) }
        next.entries.removeAll { entryIDs.contains($0.id) }
        next.replies.removeAll { replyIDs.contains($0.id) }
        try commit(next)
    }

    /// Discards items older than the retention window (FR-13) and returns
    /// how many were dropped. An item is expired when its timestamp is more
    /// than `retentionSeconds` before `now`. Throws `OfflineQueueError`.
    @discardableResult
    public func purgeExpired(now: Date, retentionSeconds: Double) throws -> Int {
        let cutoff = now.addingTimeInterval(-retentionSeconds)
        var next = current
        next.events.removeAll { $0.timestamp < cutoff }
        next.entries.removeAll { $0.timestamp < cutoff }
        next.replies.removeAll { $0.timestamp < cutoff }
        let dropped = current.count - next.count
        guard dropped > 0 else { return 0 }
        try commit(next)
        logger.warning("dropped \(dropped, privacy: .public) queued item(s) past retention")
        return dropped
    }

    private func commit(_ next: QueueContents) throws {
        guard next != current else { return }
        try store.save(next)
        current = next
    }
}
