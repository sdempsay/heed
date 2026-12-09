import Foundation
import XCTest
@testable import HeedAgent

/// Shared, ordered record of everything delivered to the "service".
final class DeliveryLog: @unchecked Sendable {
    private(set) var calls: [String] = []
    func add(_ call: String) { calls.append(call) }
}

/// Event sender that logs each event id and fails per its script.
final class ScriptedEventSender: EventSending, @unchecked Sendable {
    private let log: DeliveryLog
    var error: (any Error)?
    /// A whole-batch error raised only for batches with more than one event.
    var batchError: (any Error)?
    /// Event ids that fail with a permanent error when sent alone.
    var poison: Set<String> = []
    var result: EventsResult?
    private(set) var batches: [[String]] = []

    init(log: DeliveryLog) { self.log = log }

    func send(events: [PresenceEvent]) async throws -> EventsResult? {
        batches.append(events.map(\.id))
        if let error { throw error }
        if events.count > 1, let batchError { throw batchError }
        if events.count == 1, poison.contains(events[0].id) {
            throw EventDeliveryError.permanent(statusCode: 400, body: "bad")
        }
        for event in events { log.add("event:\(event.id)") }
        return result
    }
}

/// Entry/reply delivery that logs ids and fails per its script.
final class ScriptedDelivery: QueueDelivering, @unchecked Sendable {
    private let log: DeliveryLog
    var error: (any Error)?
    /// Ids that fail with this error instead of `error`.
    var failures: [String: any Error] = [:]

    init(log: DeliveryLog) { self.log = log }

    func deliver(entry: EntryRecord) async throws {
        if let failure = failures[entry.id] ?? error { throw failure }
        log.add("entry:\(entry.id)")
    }

    func deliver(reply: ReplyRecord) async throws {
        if let failure = failures[reply.id] ?? error { throw failure }
        log.add("reply:\(reply.id)")
    }
}

@MainActor
final class RecordingStatusSink: SyncStatusReceiving {
    private(set) var updates: [SyncStatus] = []
    var latest: SyncStatus? { updates.last }

    func update(_ status: SyncStatus) { updates.append(status) }
}

final class MutableClock: @unchecked Sendable {
    var date: Date
    init(_ date: Date) { self.date = date }
}

@MainActor
final class SyncCoordinatorTests: XCTestCase {
    private let base = Date(timeIntervalSince1970: 1_765_200_000)
    private let log = DeliveryLog()
    private let store = FakeQueueStore()
    private let sink = RecordingStatusSink()
    private lazy var sender = ScriptedEventSender(log: log)
    private lazy var delivery = ScriptedDelivery(log: log)
    private lazy var clock = MutableClock(base)

    private func makeCoordinator(retention: Double = 1_209_600) -> SyncCoordinator {
        SyncCoordinator(
            queue: OfflineQueue(store: store), eventSender: sender, delivery: delivery,
            status: sink, retentionSeconds: retention,
            now: { [clock] in clock.date }, zone: { "America/Chicago" })
    }

    private func event(_ id: String, at offset: Double = 0) -> PresenceEvent {
        PresenceEvent(id: id, type: .active, timestamp: base.addingTimeInterval(offset), zone: "America/Chicago")
    }

    private func prompt(_ id: String) -> PendingPrompt {
        PendingPrompt(id: id, text: "?", policy: .ask, receivedAt: base)
    }

    private let down = EventDeliveryError.transient(reason: "timeout")

    private func reachable(_ coordinator: SyncCoordinator) async -> Bool {
        await coordinator.stateReachable(config: .defaults)
    }

    // MARK: live path

    func testOnlineSendsLiveAndQueuesNothing() async throws {
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("E1")])
        try await coordinator.send(.checkIn(notes: "hi"), for: prompt("N1"), at: base)
        try await coordinator.send(.snooze15, for: prompt("R1"), at: base)
        XCTAssertEqual(log.calls, ["event:E1", "entry:N1", "reply:R1"])
        XCTAssertTrue(store.stored.isEmpty)
        let offline = await coordinator.isOffline()
        XCTAssertFalse(offline)
    }

    // MARK: queueing while offline

    func testTransientFailureQueuesWithIdsAndTimestampsAndWarns() async throws {
        sender.error = down
        delivery.error = down
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("E1")])
        try await coordinator.send(.checkIn(notes: "Fixed HAProxy"), for: prompt("N1"), at: base)
        try await coordinator.send(.inMeeting(durationMinutes: 45), for: prompt("R1"), at: base)

        XCTAssertEqual(store.stored.events.map(\.id), ["E1"])
        XCTAssertEqual(store.stored.entries, [
            EntryRecord(id: "N1", timestamp: base, zone: "America/Chicago", notes: "Fixed HAProxy"),
        ])
        XCTAssertEqual(store.stored.replies, [
            ReplyRecord(id: "R1", kind: .inMeeting, durationMinutes: 45, timestamp: base, zone: "America/Chicago"),
        ])
        let offline = await coordinator.isOffline()
        XCTAssertTrue(offline)
        XCTAssertEqual(sink.latest?.state, .unreachable(reason: "timeout"))
        XCTAssertEqual(sink.latest?.queuedCount, 3)
        XCTAssertNotNil(sink.latest?.warning)
    }

    func testNewItemsDoNotOvertakeLeftoversFromAPreviousRun() async throws {
        // Fresh launch: state is online, but the last run left E0 queued. New
        // items must queue behind it instead of arriving first.
        store.stored = QueueContents(events: [event("E0", at: -60)], entries: [], replies: [])
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("E1")])
        try await coordinator.send(.checkIn(notes: "a"), for: prompt("N1"), at: base)
        XCTAssertTrue(log.calls.isEmpty)
        XCTAssertEqual(store.stored.events.map(\.id), ["E0", "E1"])
        XCTAssertEqual(store.stored.entries.map(\.id), ["N1"])

        // The first successful poll then drains them in order.
        _ = await reachable(coordinator)
        XCTAssertEqual(log.calls, ["event:E0", "event:E1", "entry:N1"])
    }

    // MARK: flush order and reconnect

    func testReconnectFlushesEventsThenEntriesThenRepliesPreservingOrder() async throws {
        sender.error = down
        delivery.error = down
        let coordinator = makeCoordinator()
        // Interleave types while offline.
        try await coordinator.send(.snooze15, for: prompt("R1"), at: base)
        _ = try await coordinator.send(events: [event("E1")])
        try await coordinator.send(.checkIn(notes: "a"), for: prompt("N1"), at: base)
        _ = try await coordinator.send(events: [event("E2")])
        try await coordinator.send(.inMeeting(durationMinutes: 15), for: prompt("R2"), at: base)
        try await coordinator.send(.checkIn(notes: "b"), for: prompt("N2"), at: base)

        sender.error = nil
        delivery.error = nil
        let flushed = await reachable(coordinator)

        XCTAssertTrue(flushed)
        XCTAssertEqual(log.calls, ["event:E1", "event:E2", "entry:N1", "entry:N2", "reply:R1", "reply:R2"])
        XCTAssertEqual(sender.batches, [["E1", "E2"]]) // one batch, original order
        XCTAssertTrue(store.stored.isEmpty)
        let offline = await coordinator.isOffline()
        XCTAssertFalse(offline)
        XCTAssertNil(sink.latest?.warning)
    }

    func testReconnectWithEmptyQueueReportsNothingFlushed() async {
        let coordinator = makeCoordinator()
        let flushed = await reachable(coordinator)
        XCTAssertFalse(flushed)
    }

    func testTransientFailureMidFlushKeepsTheRestInOrder() async throws {
        sender.error = down
        delivery.error = down
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("E1")])
        for id in ["N1", "N2", "N3"] {
            try await coordinator.send(.checkIn(notes: id), for: prompt(id), at: base)
        }
        try await coordinator.send(.snooze15, for: prompt("R1"), at: base)

        sender.error = nil
        delivery.error = nil
        delivery.failures["N2"] = down
        let flushed = await reachable(coordinator)

        XCTAssertTrue(flushed) // E1 and N1 did go out
        XCTAssertEqual(log.calls, ["event:E1", "entry:N1"])
        XCTAssertEqual(store.stored.entries.map(\.id), ["N2", "N3"])
        XCTAssertEqual(store.stored.replies.map(\.id), ["R1"]) // replies never jump ahead
        XCTAssertEqual(sink.latest?.state, .unreachable(reason: "timeout"))
        XCTAssertEqual(sink.latest?.queuedCount, 3)

        // Next successful poll finishes the job.
        delivery.failures = [:]
        _ = await reachable(coordinator)
        XCTAssertEqual(log.calls, ["event:E1", "entry:N1", "entry:N2", "entry:N3", "reply:R1"])
        XCTAssertTrue(store.stored.isEmpty)
        XCTAssertNil(sink.latest?.warning)
    }

    func testEventFailureStopsBeforeEntriesAndReplies() async throws {
        sender.error = down
        delivery.error = down
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("E1")])
        try await coordinator.send(.checkIn(notes: "a"), for: prompt("N1"), at: base)
        delivery.error = nil
        let flushed = await reachable(coordinator) // events still failing
        XCTAssertFalse(flushed)
        XCTAssertTrue(log.calls.isEmpty)
        XCTAssertEqual(store.stored.count, 2)
    }

    // MARK: failure classification

    func testUnauthorizedStopsSyncKeepsDataAndWarns() async throws {
        sender.error = EventDeliveryError.unauthorized
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("E1")])
        XCTAssertEqual(store.stored.events.map(\.id), ["E1"])
        XCTAssertEqual(sink.latest?.state, .unauthorized)
        XCTAssertTrue(sink.latest?.warning?.contains("rejected the API key") ?? false)

        // A flush that hits 401 keeps everything and stays in the failing state.
        let flushed = await reachable(coordinator)
        XCTAssertFalse(flushed)
        XCTAssertEqual(store.stored.events.map(\.id), ["E1"])
        XCTAssertEqual(sink.latest?.state, .unauthorized)
        let offline = await coordinator.isOffline()
        XCTAssertTrue(offline)
    }

    func testUnauthorizedAnswerIsQueuedNotLost() async throws {
        delivery.error = EventDeliveryError.unauthorized
        let coordinator = makeCoordinator()
        try await coordinator.send(.checkIn(notes: "a"), for: prompt("N1"), at: base)
        XCTAssertEqual(store.stored.entries.map(\.id), ["N1"])
        XCTAssertEqual(sink.latest?.state, .unauthorized)
    }

    func testPollerReportedUnauthorizedWarns() async {
        let coordinator = makeCoordinator()
        await coordinator.stateFailed(EventDeliveryError.unauthorized)
        XCTAssertEqual(sink.latest?.state, .unauthorized)
        let offline = await coordinator.isOffline()
        XCTAssertTrue(offline)
    }

    func testMissingKeyQueuesAndWarnsThenRecovers() async throws {
        sender.error = ApiKeyError.keyMissing(service: "s", account: "a")
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("E1")])
        XCTAssertEqual(store.stored.events.map(\.id), ["E1"])
        XCTAssertEqual(sink.latest?.state, .apiKeyUnavailable)
        XCTAssertTrue(sink.latest?.warning?.contains("Keychain") ?? false)

        sender.error = nil // key added to the Keychain
        _ = await reachable(coordinator)
        XCTAssertTrue(store.stored.isEmpty)
        XCTAssertNil(sink.latest?.warning)
    }

    func testPermanentRejectionOfQueuedEntryDropsItAndContinues() async throws {
        delivery.error = down
        let coordinator = makeCoordinator()
        try await coordinator.send(.checkIn(notes: "bad"), for: prompt("N1"), at: base)
        try await coordinator.send(.checkIn(notes: "good"), for: prompt("N2"), at: base)
        try await coordinator.send(.snooze15, for: prompt("R1"), at: base)

        delivery.error = nil
        delivery.failures["N1"] = EventDeliveryError.permanent(statusCode: 400, body: "bad")
        _ = await reachable(coordinator)
        XCTAssertEqual(log.calls, ["entry:N2", "reply:R1"])
        XCTAssertTrue(store.stored.isEmpty) // the 400 item is gone, not retried forever
        XCTAssertNil(sink.latest?.warning)
    }

    func testWholeBatch400FallsBackToPerEventAndDropsOnlyThePoisonedOne() async throws {
        sender.error = down
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("E1")])
        _ = try await coordinator.send(events: [event("E2")])
        _ = try await coordinator.send(events: [event("E3")])

        sender.error = nil
        sender.batchError = EventDeliveryError.permanent(statusCode: 400, body: "bad")
        sender.poison = ["E2"]
        _ = await reachable(coordinator)
        XCTAssertEqual(log.calls, ["event:E1", "event:E3"])
        XCTAssertTrue(store.stored.isEmpty)
    }

    func testRejectedItemsInA200ResultAreDroppedNotRetried() async throws {
        sender.error = down
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("E1"), event("E2")])
        sender.error = nil
        sender.result = EventsResult(
            accepted: ["E1"], duplicates: [],
            rejected: [.init(index: 1, id: "E2", reason: "timestamp is too far in the future")])
        _ = await reachable(coordinator)
        XCTAssertTrue(store.stored.isEmpty)
    }

    func testLiveEventPermanentRejectionIsDroppedAndDoesNotMarkOffline() async throws {
        sender.error = EventDeliveryError.permanent(statusCode: 400, body: "bad")
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("E1")])
        XCTAssertTrue(store.stored.isEmpty)
        let offline = await coordinator.isOffline()
        XCTAssertFalse(offline)
    }

    func testLiveAnswerPermanentRejectionIsThrownAndNotQueued() async {
        delivery.error = EventDeliveryError.permanent(statusCode: 400, body: "bad")
        let coordinator = makeCoordinator()
        do {
            try await coordinator.send(.checkIn(notes: "a"), for: prompt("N1"), at: base)
            XCTFail("expected permanent error")
        } catch EventDeliveryError.permanent(let status, _) {
            XCTAssertEqual(status, 400)
        } catch {
            XCTFail("unexpected \(error)")
        }
        XCTAssertTrue(store.stored.isEmpty)
    }

    func testAnswerFailsLoudlyWhenItCanBeNeitherSentNorSaved() async {
        delivery.error = down
        store.saveError = OfflineQueueError.unwritable(path: "p", underlying: CocoaError(.fileWriteNoPermission))
        let coordinator = makeCoordinator()
        do {
            try await coordinator.send(.checkIn(notes: "a"), for: prompt("N1"), at: base)
            XCTFail("expected queue error")
        } catch OfflineQueueError.unwritable {
            // expected: PromptCenter keeps the prompt pending
        } catch {
            XCTFail("unexpected \(error)")
        }
    }

    // MARK: retention and persistence

    func testExpiredItemsAreDroppedAtFourteenDaysNotDelivered() async throws {
        sender.error = down
        delivery.error = down
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("old", at: 0)])
        try await coordinator.send(.checkIn(notes: "old"), for: prompt("N-old"), at: base)
        let fourteenDaysLater = base.addingTimeInterval(1_209_600 + 1)
        clock.date = fourteenDaysLater
        _ = try await coordinator.send(events: [event("new", at: 1_209_600 + 1)])
        XCTAssertEqual(store.stored.events.map(\.id), ["new"])
        XCTAssertTrue(store.stored.entries.isEmpty)
        XCTAssertEqual(sink.latest?.queuedCount, 1)
    }

    func testReachableAdoptsTheBackendRetention() async throws {
        sender.error = down
        let coordinator = makeCoordinator()
        _ = try await coordinator.send(events: [event("old", at: 0)])
        clock.date = base.addingTimeInterval(7_200)
        sender.error = down // flush fails, so the purge outcome stays visible
        let shortRetention = AgentConfig(
            promptCadenceSeconds: 2700, idleThresholdSeconds: 900, awayThresholdSeconds: 1800,
            inputLullSeconds: 5, offlineQueueRetentionSeconds: 3_600, maxClockSkewSeconds: 300,
            workingHours: AgentConfig.defaults.workingHours, timeZone: "America/Chicago")
        _ = await coordinator.stateReachable(config: shortRetention)
        XCTAssertTrue(store.stored.isEmpty)
    }

    func testStartPublishesLeftoverQueueFromAPreviousRun() async {
        store.stored = QueueContents(events: [event("E1")], entries: [], replies: [])
        let coordinator = makeCoordinator()
        await coordinator.start()
        XCTAssertEqual(sink.latest?.queuedCount, 1)
        XCTAssertNil(sink.latest?.warning) // healthy until an attempt fails
    }

    func testUnchangedStatusIsNotRepublished() async throws {
        sender.error = down
        let coordinator = makeCoordinator()
        await coordinator.stateFailed(down)
        await coordinator.stateFailed(down)
        XCTAssertEqual(sink.updates.count, 1)
    }
}
