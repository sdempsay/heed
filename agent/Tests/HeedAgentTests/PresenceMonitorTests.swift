import Foundation
import XCTest
@testable import HeedAgent

/// Records every batch the monitor tries to send; can be told to fail.
/// Not thread-safe by design: tests only touch it between awaited
/// monitor calls, so access is serialized.
final class FakeEventSender: EventSending, @unchecked Sendable {
    private(set) var batches: [[PresenceEvent]] = []
    var error: (any Error)?
    var result: EventsResult?

    func send(events: [PresenceEvent]) async throws -> EventsResult? {
        batches.append(events)
        if let error { throw error }
        return result
    }

    /// All event types sent so far, in order.
    func sentTypes() -> [PresenceEventType] {
        batches.flatMap { $0.map(\.type) }
    }
}

/// Idle time the test controls between calls.
final class FakeIdleTimeProvider: IdleTimeProviding, @unchecked Sendable {
    var seconds: Double

    init(seconds: Double) {
        self.seconds = seconds
    }

    func idleSeconds() -> Double { seconds }
}

/// API key from a fixed string; throws when configured to.
struct StubApiKeyProvider: ApiKeyProviding {
    var key: String?

    func apiKey() throws -> String {
        guard let key else { throw ApiKeyError.keyMissing(service: "stub", account: "stub") }
        return key
    }
}

final class PresenceMonitorTests: XCTestCase {
    private func makeMonitor(
        idleSeconds: Double,
        sender: FakeEventSender,
        threshold: Double = 900
    ) -> (PresenceMonitor, FakeIdleTimeProvider) {
        let idle = FakeIdleTimeProvider(seconds: idleSeconds)
        let monitor = PresenceMonitor(
            idleProvider: idle,
            idleThresholdSeconds: threshold,
            sender: sender)
        return (monitor, idle)
    }

    func testStartEmitsActiveAnchorWhenActive() async {
        let sender = FakeEventSender()
        let (monitor, _) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        let types = sender.sentTypes()
        XCTAssertEqual(types, [.active])
        let state = await monitor.state
        XCTAssertEqual(state, .active)
    }

    func testStartEmitsIdleAnchorWhenIdlePastThreshold() async {
        let sender = FakeEventSender()
        let (monitor, _) = makeMonitor(idleSeconds: 1200, sender: sender)
        await monitor.start()
        let types = sender.sentTypes()
        XCTAssertEqual(types, [.idle])
        let state = await monitor.state
        XCTAssertEqual(state, .idle)
    }

    func testTickEmitsIdleWhenThresholdCrossed() async {
        let sender = FakeEventSender()
        let (monitor, idle) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        idle.seconds = 950
        await monitor.tick()
        let types = sender.sentTypes()
        XCTAssertEqual(types, [.active, .idle])
    }

    func testTickDoesNotRepeatIdleWhileStillIdle() async {
        let sender = FakeEventSender()
        let (monitor, idle) = makeMonitor(idleSeconds: 1200, sender: sender)
        await monitor.start()
        await monitor.tick()
        await monitor.tick()
        let types = sender.sentTypes()
        // One idle anchor from start; ticks while already idle send nothing.
        XCTAssertEqual(types, [.idle])
    }

    func testTickEmitsActiveOnReturn() async {
        let sender = FakeEventSender()
        let (monitor, idle) = makeMonitor(idleSeconds: 1200, sender: sender)
        await monitor.start()
        idle.seconds = 5
        await monitor.tick()
        let types = sender.sentTypes()
        XCTAssertEqual(types, [.idle, .active])
        let state = await monitor.state
        XCTAssertEqual(state, .active)
    }

    func testTickSkippedWhileLocked() async {
        let sender = FakeEventSender()
        let (monitor, idle) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        await monitor.screenLocked()
        idle.seconds = 5000
        await monitor.tick()
        let types = sender.sentTypes()
        // No idle event while locked, however idle the clock says.
        XCTAssertEqual(types, [.active, .locked])
    }

    func testScreenLockedEmitsOnce() async {
        let sender = FakeEventSender()
        let (monitor, _) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        await monitor.screenLocked()
        await monitor.screenLocked()
        let types = sender.sentTypes()
        XCTAssertEqual(types, [.active, .locked])
        let state = await monitor.state
        XCTAssertEqual(state, .locked)
    }

    func testScreenUnlockedNoOpWhenNotLocked() async {
        let sender = FakeEventSender()
        let (monitor, _) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        await monitor.screenUnlocked()
        let types = sender.sentTypes()
        XCTAssertEqual(types, [.active])
    }

    func testScreenUnlockedEmitsActiveWhenRecentlyActive() async {
        let sender = FakeEventSender()
        let (monitor, idle) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        await monitor.screenLocked()
        idle.seconds = 3
        await monitor.screenUnlocked()
        let types = sender.sentTypes()
        XCTAssertEqual(types, [.active, .locked, .active])
        let state = await monitor.state
        XCTAssertEqual(state, .active)
    }

    func testScreenUnlockedEmitsIdleWhenIdlePastThreshold() async {
        let sender = FakeEventSender()
        let (monitor, idle) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        await monitor.screenLocked()
        idle.seconds = 2000
        await monitor.screenUnlocked()
        let types = sender.sentTypes()
        XCTAssertEqual(types, [.active, .locked, .idle])
        let state = await monitor.state
        XCTAssertEqual(state, .idle)
    }

    func testSystemWokeEmitsWokeAndStaysActive() async {
        let sender = FakeEventSender()
        let (monitor, _) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        await monitor.systemWoke()
        let types = sender.sentTypes()
        XCTAssertEqual(types, [.active, .woke])
        let state = await monitor.state
        XCTAssertEqual(state, .active)
    }

    func testSystemWokeWhileLockedStaysLocked() async {
        let sender = FakeEventSender()
        let (monitor, _) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        await monitor.screenLocked()
        await monitor.systemWoke()
        let types = sender.sentTypes()
        XCTAssertEqual(types, [.active, .locked, .woke])
        let state = await monitor.state
        XCTAssertEqual(state, .locked)
    }

    func testUnauthorizedHaltsSync() async {
        let sender = FakeEventSender()
        sender.error = EventDeliveryError.unauthorized
        let (monitor, _) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        let halted = await monitor.isHalted
        XCTAssertTrue(halted)
        // Further sensing does not attempt delivery after a 401.
        await monitor.screenLocked()
        let batches = sender.batches
        XCTAssertEqual(batches.count, 1)
    }

    func testTransientFailureIsLoggedButDeliveryContinues() async {
        let sender = FakeEventSender()
        sender.error = EventDeliveryError.transient(reason: "boom")
        let (monitor, idle) = makeMonitor(idleSeconds: 10, sender: sender)
        await monitor.start()
        // State still advances even though delivery failed...
        idle.seconds = 1200
        await monitor.tick()
        let state = await monitor.state
        XCTAssertEqual(state, .idle)
        // ...and later sends are still attempted.
        sender.error = nil
        idle.seconds = 5
        await monitor.tick()
        let batches = sender.batches
        XCTAssertEqual(batches.count, 3)
        let halted = await monitor.isHalted
        XCTAssertFalse(halted)
    }

    func testEventsCarryUniqueIdsAndUtcTimestamps() async {
        let sender = FakeEventSender()
        let fixed = Date(timeIntervalSince1970: 1_765_200_000)
        let idle = FakeIdleTimeProvider(seconds: 10)
        let monitor = PresenceMonitor(
            idleProvider: idle,
            sender: sender,
            now: { fixed })
        await monitor.start()
        await monitor.screenLocked()
        let batches = sender.batches
        let events = batches.flatMap { $0 }
        XCTAssertEqual(events.count, 2)
        XCTAssertEqual(Set(events.map(\.id)).count, 2)
        for event in events {
            XCTAssertEqual(event.zone, TimeZone.current.identifier)
            XCTAssertEqual(HeedISO8601.string(from: event.timestamp),
                           HeedISO8601.string(from: fixed))
            XCTAssertTrue(event.timestamp == fixed)
        }
    }
}
