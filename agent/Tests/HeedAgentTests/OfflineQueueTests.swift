import Foundation
import XCTest
@testable import HeedAgent

/// In-memory queue store that can be told to fail writes.
final class FakeQueueStore: QueueStoring, @unchecked Sendable {
    var stored = QueueContents.empty
    var saveError: (any Error)?
    private(set) var saves = 0

    func load() throws -> QueueContents { stored }

    func save(_ contents: QueueContents) throws {
        if let saveError { throw saveError }
        saves += 1
        stored = contents
    }
}

final class OfflineQueueTests: XCTestCase {
    private var directory: URL!
    private let base = Date(timeIntervalSince1970: 1_765_200_000) // 2025-12-08T13:20:00Z
    private let fourteenDays = 1_209_600.0

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("heed-queue-\(UUID().uuidString)")
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    private var queuePath: String { directory.appendingPathComponent("nested/offline-queue.json").path }

    private func event(_ id: String, at offset: Double = 0) -> PresenceEvent {
        PresenceEvent(id: id, type: .active, timestamp: base.addingTimeInterval(offset), zone: "America/Chicago")
    }

    private func entry(_ id: String, at offset: Double = 0) -> EntryRecord {
        EntryRecord(id: id, timestamp: base.addingTimeInterval(offset), zone: "America/Chicago", notes: "n-\(id)")
    }

    private func reply(_ id: String, at offset: Double = 0) -> ReplyRecord {
        ReplyRecord(id: id, kind: .inMeeting, durationMinutes: 45,
                    timestamp: base.addingTimeInterval(offset), zone: "America/Chicago")
    }

    func testQueuePersistsAcrossRestartInOrder() async throws {
        let first = OfflineQueue(store: FileQueueStore(path: queuePath))
        try await first.append(events: [event("E1"), event("E2")])
        try await first.append(entry: entry("N1"))
        try await first.append(events: [event("E3")])
        try await first.append(reply: reply("R1"))
        try await first.append(entry: entry("N2"))

        let reopened = OfflineQueue(store: FileQueueStore(path: queuePath))
        let contents = await reopened.contents
        XCTAssertEqual(contents.events.map(\.id), ["E1", "E2", "E3"])
        XCTAssertEqual(contents.entries.map(\.id), ["N1", "N2"])
        XCTAssertEqual(contents.replies.map(\.id), ["R1"])
        XCTAssertEqual(contents.entries.first, entry("N1"))
        XCTAssertEqual(contents.replies.first, reply("R1"))
    }

    func testFileIsUserOnlyAndStoresUtcTimestamps() async throws {
        let queue = OfflineQueue(store: FileQueueStore(path: queuePath))
        try await queue.append(events: [event("E1")])
        let attributes = try FileManager.default.attributesOfItem(atPath: queuePath)
        XCTAssertEqual(attributes[.posixPermissions] as? Int, 0o600)
        let text = try String(contentsOfFile: queuePath, encoding: .utf8)
        XCTAssertTrue(text.contains("2025-12-08T13:20:00Z"), text)
        // No leftover temp file from the atomic swap.
        XCTAssertFalse(FileManager.default.fileExists(atPath: queuePath + ".tmp"))
    }

    func testPermissionsStayUserOnlyAfterRewrite() async throws {
        let queue = OfflineQueue(store: FileQueueStore(path: queuePath))
        try await queue.append(events: [event("E1")])
        try await queue.append(events: [event("E2")])
        let attributes = try FileManager.default.attributesOfItem(atPath: queuePath)
        XCTAssertEqual(attributes[.posixPermissions] as? Int, 0o600)
    }

    func testDefaultLocationIsApplicationSupportHeed() {
        // The documented path; constructing the store must not touch disk.
        let expected = NSHomeDirectory() + "/Library/Application Support/Heed/offline-queue.json"
        let mirror = Mirror(reflecting: FileQueueStore())
        XCTAssertEqual(mirror.children.first?.value as? String, expected)
    }

    func testAppendingAKnownIdIsANoOp() async throws {
        let store = FakeQueueStore()
        let queue = OfflineQueue(store: store)
        try await queue.append(events: [event("E1")])
        try await queue.append(events: [event("E1"), event("E2")])
        try await queue.append(entry: entry("N1"))
        try await queue.append(entry: entry("N1"))
        try await queue.append(reply: reply("R1"))
        try await queue.append(reply: reply("R1"))
        let contents = await queue.contents
        XCTAssertEqual(contents.events.map(\.id), ["E1", "E2"])
        XCTAssertEqual(contents.entries.count, 1)
        XCTAssertEqual(contents.replies.count, 1)
        XCTAssertEqual(store.saves, 4) // the three duplicate-only appends wrote nothing
    }

    func testRemoveDropsOnlyNamedItems() async throws {
        let queue = OfflineQueue(store: FakeQueueStore())
        try await queue.append(events: [event("E1"), event("E2")])
        try await queue.append(entry: entry("N1"))
        try await queue.append(reply: reply("R1"))
        try await queue.remove(eventIDs: ["E1"], entryIDs: ["N1"])
        let contents = await queue.contents
        XCTAssertEqual(contents.events.map(\.id), ["E2"])
        XCTAssertTrue(contents.entries.isEmpty)
        XCTAssertEqual(contents.replies.map(\.id), ["R1"])
    }

    func testRetentionDropsItemsOlderThanFourteenDaysOnly() async throws {
        let store = FakeQueueStore()
        let queue = OfflineQueue(store: store)
        let now = base.addingTimeInterval(fourteenDays + 100)
        // Ages at `now`: just over 14 d, exactly 14 d, just under 14 d.
        try await queue.append(events: [event("old", at: 0), event("edge", at: 100), event("fresh", at: 101)])
        try await queue.append(entry: entry("old-entry", at: 99))
        try await queue.append(entry: entry("fresh-entry", at: 5_000))
        try await queue.append(reply: reply("old-reply", at: 0))
        try await queue.append(reply: reply("fresh-reply", at: 5_000))

        let dropped = try await queue.purgeExpired(now: now, retentionSeconds: fourteenDays)
        XCTAssertEqual(dropped, 3)
        let contents = await queue.contents
        XCTAssertEqual(contents.events.map(\.id), ["edge", "fresh"])
        XCTAssertEqual(contents.entries.map(\.id), ["fresh-entry"])
        XCTAssertEqual(contents.replies.map(\.id), ["fresh-reply"])
        XCTAssertEqual(store.stored, contents) // persisted, not just in memory
    }

    func testRetentionFollowsTheBackendConfiguredWindow() async throws {
        let queue = OfflineQueue(store: FakeQueueStore())
        try await queue.append(events: [event("a", at: 0), event("b", at: 3_000)])
        try await queue.purgeExpired(now: base.addingTimeInterval(3_600), retentionSeconds: 1_800)
        let ids = await queue.contents.events.map(\.id)
        XCTAssertEqual(ids, ["b"])
    }

    func testPurgeWithNothingExpiredDoesNotWrite() async throws {
        let store = FakeQueueStore()
        let queue = OfflineQueue(store: store)
        try await queue.append(events: [event("E1")])
        let saves = store.saves
        let dropped = try await queue.purgeExpired(now: base, retentionSeconds: fourteenDays)
        XCTAssertEqual(dropped, 0)
        XCTAssertEqual(store.saves, saves)
    }

    func testFailedWriteLeavesQueueUnchangedAndThrows() async throws {
        let store = FakeQueueStore()
        let queue = OfflineQueue(store: store)
        try await queue.append(events: [event("E1")])
        store.saveError = OfflineQueueError.unwritable(path: "p", underlying: CocoaError(.fileWriteNoPermission))
        do {
            try await queue.append(events: [event("E2")])
            XCTFail("expected a write failure")
        } catch OfflineQueueError.unwritable {
            // expected
        }
        let ids = await queue.contents.events.map(\.id)
        XCTAssertEqual(ids, ["E1"])
    }

    func testCorruptFileStartsEmptyAndIsReplacedOnNextSave() async throws {
        try FileManager.default.createDirectory(
            at: directory.appendingPathComponent("nested"), withIntermediateDirectories: true)
        try Data("{nope".utf8).write(to: URL(fileURLWithPath: queuePath))
        XCTAssertThrowsError(try FileQueueStore(path: queuePath).load())
        let queue = OfflineQueue(store: FileQueueStore(path: queuePath))
        let initial = await queue.contents
        XCTAssertTrue(initial.isEmpty)
        try await queue.append(events: [event("E1")])
        XCTAssertEqual(try FileQueueStore(path: queuePath).load().events.map(\.id), ["E1"])
    }

    func testWireShapeOfQueuedRecords() throws {
        let entryJSON = try XCTUnwrap(JSONSerialization.jsonObject(
            with: JSONEncoder().encode(entry("N1"))) as? [String: Any])
        XCTAssertEqual(Set(entryJSON.keys), ["id", "timestamp", "zone", "notes"])
        XCTAssertEqual(entryJSON["timestamp"] as? String, "2025-12-08T13:20:00Z")
        let snooze = ReplyRecord(id: "R", kind: .snooze15, durationMinutes: nil, timestamp: base, zone: "Z")
        let replyJSON = try XCTUnwrap(JSONSerialization.jsonObject(
            with: JSONEncoder().encode(snooze)) as? [String: Any])
        XCTAssertEqual(replyJSON["kind"] as? String, "snooze-15")
        XCTAssertNil(replyJSON["durationMinutes"])
    }
}
