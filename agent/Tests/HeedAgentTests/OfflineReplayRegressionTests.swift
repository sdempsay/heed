import Foundation
import XCTest
@testable import HeedAgent

/// One transport attempt with its exact wire record, so tests can assert
/// original ids and timestamps on captured payloads rather than on a
/// drained disk queue.
enum Attempt: Equatable, Sendable {
    case events([PresenceEvent])
    case entry(EntryRecord)
    case reply(ReplyRecord)
}

/// A scripted "service" that models the documented ID-dedup contract:
/// every accepted id is remembered, and re-delivering a known id is a
/// silent no-op that is NOT recorded as a second logical record. The
/// attempt log is separate from the logical records, so a test can
/// distinguish the intentional second transport attempt from duplicate
/// persistence.
///
/// `acceptThenFail` makes one delivery record as accepted and then throw a
/// transient error before the agent removes it locally — the
/// commit-before-ack window of issue #31.
actor DedupingScriptedTransport: QueueDelivering, EventSending {
    /// Ids the "service" has accepted (logical records), in arrival order.
    private(set) var storedIds: [String] = []
    /// Every transport attempt, including retries of already-stored ids.
    private(set) var attempts: [Attempt] = []
    /// Ids whose next delivery accepts, then fails transiently.
    var acceptThenFail: Set<String> = []
    /// Error raised for deliveries not covered by `acceptThenFail`.
    var error: (any Error)?

    private let transient = EventDeliveryError.transient(reason: "connection reset")

    /// Seeds the ids the "service" already accepted, as a restart of the
    /// service-side dedup state would.
    func seedStored(_ ids: [String]) { storedIds = ids }

    /// Scripts one delivery to accept, then fail transiently.
    func scriptAcceptThenFail(_ ids: Set<String>) { acceptThenFail = ids }

    /// Scripts a blanket failure for deliveries not covered by
    /// `acceptThenFail`; passing nil clears the script.
    func scriptError(_ error: (any Error)?) { self.error = error }

    /// Local snapshots for XCTest assertions outside the actor.
    func snapshot() async -> (attempts: [Attempt], storedIds: [String]) {
        (attempts, storedIds)
    }

    // MARK: QueueDelivering

    func deliver(entry: EntryRecord) async throws {
        attempts.append(.entry(entry))
        if acceptThenFail.contains(entry.id) {
            acceptThenFail.remove(entry.id)
            record(entry.id)
            throw transient
        }
        if let error { throw error }
        record(entry.id)
    }

    func deliver(reply: ReplyRecord) async throws {
        attempts.append(.reply(reply))
        if acceptThenFail.contains(reply.id) {
            acceptThenFail.remove(reply.id)
            record(reply.id)
            throw transient
        }
        if let error { throw error }
        record(reply.id)
    }

    // MARK: EventSending

    func send(events: [PresenceEvent]) async throws -> EventsResult? {
        attempts.append(.events(events))
        if let error { throw error }
        var duplicates: [String] = []
        for event in events {
            if storedIds.contains(event.id) {
                duplicates.append(event.id)
            } else {
                record(event.id)
            }
        }
        return EventsResult(accepted: [], duplicates: duplicates, rejected: [])
    }

    private func record(_ id: String) {
        guard !storedIds.contains(id) else { return } // dedup: one logical record
        storedIds.append(id)
    }
}

/// Disk-backed restart/replay regression coverage for issue #31: real
/// `OfflineQueue`/`FileQueueStore` in a unique temporary directory, a fixed
/// injected clock, and the scripted deduping transport above. Every restart
/// boundary builds fresh queue and coordinator instances, so assertions
/// observe actual delivery across restarts, not decoded in-memory state.
final class OfflineReplayRegressionTests: XCTestCase {
    private let base = Date(timeIntervalSince1970: 1_765_200_000) // 2025-12-08T13:20:00Z
    private var directory: URL!
    private var queuePath: String { directory.appendingPathComponent("offline-queue.json").path }

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("heed-replay-\(UUID().uuidString)")
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    private func event(_ id: String, at offset: Double = 0) -> PresenceEvent {
        PresenceEvent(id: id, type: .active, timestamp: base.addingTimeInterval(offset), zone: "America/Chicago")
    }

    private func prompt(_ id: String) -> PendingPrompt {
        PendingPrompt(id: id, text: "?", policy: .ask, receivedAt: base)
    }

    /// A fresh coordinator over the on-disk queue, with a fresh fixed clock.
    private func makeCoordinator(transport: DedupingScriptedTransport,
                                 sink: RecordingStatusSink) -> SyncCoordinator {
        let now = base // local value: no XCTest self captured in @Sendable clock
        return SyncCoordinator(
            queue: OfflineQueue(store: FileQueueStore(path: queuePath)),
            eventSender: transport, delivery: transport, status: sink,
            retentionSeconds: 1_209_600,
            now: { now }, zone: { "America/Chicago" })
    }

    private func reachable(_ coordinator: SyncCoordinator) async -> Bool {
        await coordinator.stateReachable(config: .defaults)
    }

    /// Drives the coordinator's own queue to empty, one flush per restart,
    /// so the scripted transport sees the same sequence the poller would.
    /// The transport is cleared first: a leftover transient failure would
    /// otherwise stop the very first flush.
    private func drain(_ coordinator: SyncCoordinator,
                       transport: DedupingScriptedTransport) async -> Bool {
        await transport.scriptError(nil)
        var delivered = false
        while await reachable(coordinator) { delivered = true }
        return delivered
    }

    /// One flush only: the coordinator's own queue is driven once, so a
    /// scripted accept-then-fail stops the flush exactly where the poller
    /// would stop it.
    private func flushOnce(_ coordinator: SyncCoordinator) async -> Bool {
        await reachable(coordinator)
    }

    // MARK: - Recovered replay order across restart

    func testRecoveredEventsAreDeliveredBeforeCheckInsAcrossRestart() async throws {
        // Run 1: offline, queue events, entries, and a reply in interleaved
        // order so the flush order is observable.
        let transport = DedupingScriptedTransport()
        await transport.scriptError(EventDeliveryError.transient(reason: "offline"))
        let sink = RecordingStatusSink()
        let first = makeCoordinator(transport: transport, sink: sink)
        _ = try await first.send(events: [event("E1", at: -120), event("E2", at: -60)])
        try await first.send(.checkIn(notes: "a"), for: prompt("N1"), at: base)
        try await first.send(.snooze15, for: prompt("R1"), at: base)
        try await first.send(.checkIn(notes: "b"), for: prompt("N2"), at: base.addingTimeInterval(30))
        let queued = await transport.snapshot()
        XCTAssertEqual(queued.attempts.count, 1) // the live attempt, then queued

        // Run 2 (restart): fresh queue and coordinator over the same file.
        // The transport is cleared first so the scripted offline failure
        // does not stop the very first flush.
        await transport.scriptError(nil)
        let second = makeCoordinator(transport: transport, sink: sink)
        let flushed = await drain(second, transport: transport)

        XCTAssertTrue(flushed)
        // Events first, then check-ins, then replies — FIFO within each kind.
        // The first attempt is the live delivery from run 1; the rest are
        // the recovered replay.
        let delivered = await transport.snapshot()
        XCTAssertEqual(delivered.attempts, [
            .events([event("E1", at: -120), event("E2", at: -60)]),
            .events([event("E1", at: -120), event("E2", at: -60)]),
            .entry(EntryRecord(id: "N1", timestamp: base, zone: "America/Chicago", notes: "a")),
            .entry(EntryRecord(id: "N2", timestamp: base.addingTimeInterval(30), zone: "America/Chicago", notes: "b")),
            .reply(ReplyRecord(id: "R1", kind: .snooze15, durationMinutes: nil, timestamp: base, zone: "America/Chicago")),
        ])
        XCTAssertEqual(delivered.storedIds, ["E1", "E2", "N1", "N2", "R1"])

        // Run 3 (restart): nothing left to replay.
        let third = makeCoordinator(transport: transport, sink: sink)
        let again = await reachable(third)
        XCTAssertFalse(again)
        let final = await transport.snapshot()
        XCTAssertEqual(final.attempts.count, delivered.attempts.count)
    }

    // MARK: - Partial flush and the commit-before-ack window

    func testPartialFlushPersistsOnlyTheUnacknowledgedSuffix() async throws {
        // Run 1: queue E1, N1, N2, N3, R1 while offline.
        let transport = DedupingScriptedTransport()
        await transport.scriptError(EventDeliveryError.transient(reason: "offline"))
        let sink = RecordingStatusSink()
        let first = makeCoordinator(transport: transport, sink: sink)
        _ = try await first.send(events: [event("E1")])
        for id in ["N1", "N2", "N3"] {
            try await first.send(.checkIn(notes: id), for: prompt(id), at: base)
        }
        try await first.send(.snooze15, for: prompt("R1"), at: base)

        // Run 2 (restart): E1 is accepted, then N1's delivery fails
        // transiently before the agent can remove it locally. The flush
        // stops at the first failure; the durable queue keeps the
        // unacknowledged suffix.
        let transport2 = DedupingScriptedTransport()
        await transport2.scriptAcceptThenFail(["N1"])
        let second = makeCoordinator(transport: transport2, sink: sink)
        let flushed = await flushOnce(second)

        XCTAssertTrue(flushed) // E1 and N1 did go out
        let delivered = await transport2.snapshot()
        XCTAssertEqual(delivered.attempts, [
            .events([event("E1")]),
            .entry(EntryRecord(id: "N1", timestamp: base, zone: "America/Chicago", notes: "N1")),
        ])
        XCTAssertEqual(delivered.storedIds, ["E1", "N1"]) // accepted before the failure

        // The committed file holds exactly the unacknowledged suffix: the
        // acknowledged prefix (E1) stays removed; N1, N2, N3, R1 remain.
        let stored = try FileQueueStore(path: queuePath).load()
        XCTAssertEqual(stored.events, [])
        XCTAssertEqual(stored.entries.map(\.id), ["N1", "N2", "N3"])
        XCTAssertEqual(stored.replies.map(\.id), ["R1"])

        // A transient failure before any acknowledgement must not advance the
        // durable queue: a third run whose transport fails on the first item
        // leaves the file byte-for-byte the same suffix.
        let before = try Data(contentsOf: URL(fileURLWithPath: queuePath))
        let transport3 = DedupingScriptedTransport()
        await transport3.scriptError(EventDeliveryError.transient(reason: "still down"))
        let third = makeCoordinator(transport: transport3, sink: sink)
        _ = await flushOnce(third)
        let after = try Data(contentsOf: URL(fileURLWithPath: queuePath))
        XCTAssertEqual(before, after)
        let stopped = await transport3.snapshot()
        XCTAssertEqual(stopped.attempts, [
            .entry(EntryRecord(id: "N1", timestamp: base, zone: "America/Chicago", notes: "N1")),
        ]) // stopped at the first failure
    }

    func testAcceptThenFailRetryKeepsOneLogicalRecordAndDrainsTheQueue() async throws {
        // Run 1: queue N1 and R1 while offline.
        let transport = DedupingScriptedTransport()
        await transport.scriptError(EventDeliveryError.transient(reason: "offline"))
        let sink = RecordingStatusSink()
        let first = makeCoordinator(transport: transport, sink: sink)
        try await first.send(.checkIn(notes: "a"), for: prompt("N1"), at: base)
        try await first.send(.snooze15, for: prompt("R1"), at: base)

        // Run 2 (restart): N1 is accepted then fails transiently before local
        // removal; the flush stops and the durable queue is unchanged.
        let transport2 = DedupingScriptedTransport()
        await transport2.scriptAcceptThenFail(["N1"])
        let second = makeCoordinator(transport: transport2, sink: sink)
        let flushed = await flushOnce(second)
        XCTAssertFalse(flushed) // the flush stopped at the first failure
        let afterFailure = await transport2.snapshot()
        XCTAssertEqual(afterFailure.attempts, [
            .entry(EntryRecord(id: "N1", timestamp: base, zone: "America/Chicago", notes: "a")),
        ])
        XCTAssertEqual(afterFailure.storedIds, ["N1"])
        let persisted = try FileQueueStore(path: queuePath).load()
        XCTAssertEqual(persisted.entries.map(\.id), ["N1"])
        XCTAssertEqual(persisted.replies.map(\.id), ["R1"])

        // Run 3 (restart): retry N1 with the same id and timestamp. The stub
        // models the service's documented ID-dedup contract: two transport
        // attempts, one logical stored record. R1 then delivers.
        let transport3 = DedupingScriptedTransport()
        await transport3.seedStored(afterFailure.storedIds) // the "service" remembered N1
        let third = makeCoordinator(transport: transport3, sink: sink)
        let drained = await drain(third, transport: transport3)
        XCTAssertTrue(drained)
        let retried = await transport3.snapshot()
        XCTAssertEqual(retried.attempts, [
            .entry(EntryRecord(id: "N1", timestamp: base, zone: "America/Chicago", notes: "a")),
            .reply(ReplyRecord(id: "R1", kind: .snooze15, durationMinutes: nil, timestamp: base, zone: "America/Chicago")),
        ])
        XCTAssertEqual(retried.storedIds, ["N1", "R1"]) // one logical record for N1

        // Run 4 (restart): the fresh queue has nothing left to replay.
        let transport4 = DedupingScriptedTransport()
        let fourth = makeCoordinator(transport: transport4, sink: sink)
        let again = await drain(fourth, transport: transport4)
        XCTAssertFalse(again)
        let final = await transport4.snapshot()
        XCTAssertTrue(final.attempts.isEmpty)
        XCTAssertTrue(try FileQueueStore(path: queuePath).load().isEmpty)
    }

    // MARK: - Interrupted write before the atomic rename

    func testInterruptedWriteLeavesCommittedFileInCharge() async throws {
        // A valid committed queue file plus a truncated .tmp sibling, as if a
        // save was interrupted before the atomic rename. Recovery must use
        // the committed file; the stale temp file is not consulted.
        let committed = QueueContents(events: [event("E1")], entries: [], replies: [])
        try FileQueueStore(path: queuePath).save(committed)
        let temporary = queuePath + ".tmp"
        try Data("{\"events\": [{\"id\": \"TRUNC\"".utf8).write(to: URL(fileURLWithPath: temporary))

        let recovered = try FileQueueStore(path: queuePath).load()
        XCTAssertEqual(recovered, committed)
        let queue = OfflineQueue(store: FileQueueStore(path: queuePath))
        let contents = await queue.contents
        XCTAssertEqual(contents.events.map(\.id), ["E1"])
    }
}
