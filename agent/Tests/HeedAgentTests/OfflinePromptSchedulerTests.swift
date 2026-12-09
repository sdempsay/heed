import Foundation
import XCTest
@testable import HeedAgent

final class FakeOfflineState: OfflineStateReading, @unchecked Sendable {
    var offline = true
    func isOffline() async -> Bool { offline }
}

final class FakeConfigProvider: ConfigProviding, @unchecked Sendable {
    var current = AgentConfig.defaults
    var config: AgentConfig { get async { current } }
}

@MainActor
final class OfflinePromptSchedulerTests: XCTestCase {
    private let presence = FakePresence()
    private let idle = FakeIdleTimeProvider(seconds: 5)
    private let configProvider = FakeConfigProvider()
    private let offline = FakeOfflineState()
    private let sink = FakeSink()
    /// Tuesday 2025-12-09 09:00 Chicago (15:00Z) — inside default hours.
    private let start = Date(timeIntervalSince1970: 1_765_292_400)
    private lazy var clock = MutableClock(start)

    private func makeScheduler(sleep: @escaping @Sendable (Double) async throws -> Void = { _ in }) -> OfflinePromptScheduler {
        OfflinePromptScheduler(
            presence: presence, idle: idle, config: configProvider, offline: offline, sink: sink,
            tickIntervalSeconds: 30, now: { [clock] in clock.date }, sleep: sleep)
    }

    /// Ticks every 30 s for `seconds`, returning the last outcome.
    @discardableResult
    private func advance(_ scheduler: OfflinePromptScheduler, by seconds: Double) async -> OfflinePromptScheduler.Outcome {
        var outcome = await scheduler.tick()
        var elapsed = 0.0
        while elapsed < seconds {
            clock.date = clock.date.addingTimeInterval(30)
            elapsed += 30
            outcome = await scheduler.tick()
        }
        return outcome
    }

    func testPromptsAfterFortyFiveActiveMinutesWithCannedText() async {
        let scheduler = makeScheduler()
        let early = await advance(scheduler, by: 2_670)
        XCTAssertEqual(early, .waiting(remainingSeconds: 30))
        XCTAssertTrue(sink.received.isEmpty)
        let due = await advance(scheduler, by: 30)
        XCTAssertEqual(due, .prompted)
        XCTAssertEqual(sink.received.count, 1)
        XCTAssertEqual(sink.received.first?.text, "What are you working on?")
        XCTAssertEqual(sink.received.first?.policy, .ask)
    }

    func testOnlineNeverPromptsLocally() async {
        offline.offline = false
        let scheduler = makeScheduler()
        let outcome = await advance(scheduler, by: 3_000)
        XCTAssertEqual(outcome, .online)
        XCTAssertTrue(sink.received.isEmpty)
    }

    func testTimerIsWarmWhenConnectivityDrops() async {
        offline.offline = false
        let scheduler = makeScheduler()
        await advance(scheduler, by: 2_640) // 44 minutes while online
        offline.offline = true
        let outcome = await advance(scheduler, by: 60)
        XCTAssertEqual(outcome, .prompted)
    }

    func testIdleTimeDoesNotCountTowardTheCadence() async {
        let scheduler = makeScheduler()
        await advance(scheduler, by: 1_500)
        idle.seconds = 2_000 // past the 900 s threshold
        let whileIdle = await advance(scheduler, by: 3_000)
        XCTAssertEqual(whileIdle, .inactive)
        XCTAssertTrue(sink.received.isEmpty)
        idle.seconds = 1
        let back = await advance(scheduler, by: 1_170) // 1_500 + 1_170 = 2_670, 30 s short
        XCTAssertEqual(back, .waiting(remainingSeconds: 30))
        let due = await advance(scheduler, by: 30)
        XCTAssertEqual(due, .prompted)
    }

    func testLockedOrIdlePresenceSuppresses() async {
        presence.state = .locked
        let scheduler = makeScheduler()
        let locked = await advance(scheduler, by: 3_000)
        XCTAssertEqual(locked, .inactive)
        presence.state = .idle
        let idleState = await advance(scheduler, by: 3_000)
        XCTAssertEqual(idleState, .inactive)
        let accrued = await scheduler.accruedActiveSeconds
        XCTAssertEqual(accrued, 0)
        XCTAssertTrue(sink.received.isEmpty)
    }

    func testCachedCadenceAndThresholdAreRespected() async {
        configProvider.current = AgentConfig(
            promptCadenceSeconds: 600, idleThresholdSeconds: 60, awayThresholdSeconds: 1800,
            inputLullSeconds: 5, offlineQueueRetentionSeconds: 1_209_600, maxClockSkewSeconds: 300,
            workingHours: AgentConfig.defaults.workingHours, timeZone: "America/Chicago")
        let scheduler = makeScheduler()
        idle.seconds = 120 // idle beyond the cached 60 s threshold
        let suppressed = await advance(scheduler, by: 900)
        XCTAssertEqual(suppressed, .inactive)
        idle.seconds = 1
        let due = await advance(scheduler, by: 600)
        XCTAssertEqual(due, .prompted)
    }

    func testOutsideWorkingHoursDoesNotPrompt() async {
        clock.date = Date(timeIntervalSince1970: 1_765_638_000) // Sat 2025-12-13 09:00 Chicago
        let scheduler = makeScheduler()
        let outcome = await advance(scheduler, by: 3_000)
        XCTAssertEqual(outcome, .inactive)
        XCTAssertTrue(sink.received.isEmpty)
    }

    func testSleepGapIsNotCountedAsActiveTime() async {
        let scheduler = makeScheduler()
        _ = await scheduler.tick()
        clock.date = clock.date.addingTimeInterval(2 * 3_600) // lid closed for two hours
        _ = await scheduler.tick()
        let accrued = await scheduler.accruedActiveSeconds
        XCTAssertEqual(accrued, 60) // clamped to two ticks
    }

    func testPendingPromptIsNotDuplicated() async {
        sink.accept = false
        let scheduler = makeScheduler()
        let outcome = await advance(scheduler, by: 2_700)
        XCTAssertEqual(outcome, .alreadyPending)
    }

    func testCheckInRestartsTheCadence() async {
        let scheduler = makeScheduler()
        await advance(scheduler, by: 2_700)
        XCTAssertEqual(sink.received.count, 1)
        await scheduler.noteAnswer(.checkIn(notes: "work"), at: clock.date)
        let accrued = await scheduler.accruedActiveSeconds
        XCTAssertEqual(accrued, 0)
        let next = await advance(scheduler, by: 600)
        XCTAssertEqual(next, .waiting(remainingSeconds: 2_100))
    }

    func testSnoozeHoldsPromptsForFifteenMinutes() async {
        let scheduler = makeScheduler()
        await advance(scheduler, by: 2_700)
        let answered = clock.date
        await scheduler.noteAnswer(.snooze15, at: answered)
        let held = await advance(scheduler, by: 600)
        XCTAssertEqual(held, .suppressed(until: answered.addingTimeInterval(900)))
        let due = await advance(scheduler, by: 330)
        XCTAssertEqual(due, .prompted)
    }

    func testMeetingReplyHoldsPromptsForItsDuration() async {
        let scheduler = makeScheduler()
        await advance(scheduler, by: 2_700)
        let answered = clock.date
        await scheduler.noteAnswer(.inMeeting(durationMinutes: 60), at: answered)
        let held = await advance(scheduler, by: 3_000)
        XCTAssertEqual(held, .suppressed(until: answered.addingTimeInterval(3_600)))
        let due = await advance(scheduler, by: 630)
        XCTAssertEqual(due, .prompted)
    }

    func testRunLoopTicksUntilCancelled() async {
        let recorder = SleepRecorder()
        recorder.cancelAfter = 3
        let scheduler = makeScheduler(sleep: { try await recorder.sleep($0) })
        let task = Task { await scheduler.run() }
        recorder.task = task
        await task.value
        XCTAssertEqual(recorder.delays, [30, 30, 30])
    }
}
