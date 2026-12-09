import Foundation
import XCTest
@testable import HeedAgent

final class FakeSyncReporter: SyncReporting, @unchecked Sendable {
    var flushes = false
    private(set) var reachableConfigs: [AgentConfig] = []
    private(set) var failures: [String] = []

    func stateReachable(config: AgentConfig) async -> Bool {
        reachableConfigs.append(config)
        return flushes
    }

    func stateFailed(_ error: any Error) async {
        failures.append(String(describing: error))
    }
}

@MainActor
final class StatePollerSyncTests: XCTestCase {
    private let fetcher = FakeStateFetcher()
    private let store = FakeConfigStore()
    private let presence = FakePresence()
    private let idle = FakeIdleTimeProvider(seconds: 5)
    private let sink = FakeSink()
    private let sync = FakeSyncReporter()

    private func makePoller() -> StatePoller {
        StatePoller(fetcher: fetcher, configStore: store, presence: presence, idle: idle,
                    sink: sink, sync: sync, backoff: PollBackoff(jitter: { 0.5 }))
    }

    func testSuccessfulPollReportsReachableWithAppliedConfig() async {
        fetcher.results = [.success(StateResponse(policy: .quiet))]
        _ = await makePoller().poll()
        XCTAssertEqual(sync.reachableConfigs, [.defaults])
        XCTAssertEqual(fetcher.requestedVersions.count, 1) // nothing flushed, no refresh
    }

    func testStateIsRefreshedAfterAFlushAndTheFreshPolicyDecides() async {
        sync.flushes = true
        // Before the flush the service still wanted an answer; after it, quiet.
        fetcher.results = [.success(StateResponse(policy: .ask, prompt: "stale?")),
                           .success(StateResponse(policy: .quiet))]
        let result = await makePoller().poll()
        XCTAssertEqual(fetcher.requestedVersions.count, 2)
        XCTAssertEqual(result.outcome, .suppressed(.quiet))
        XCTAssertTrue(sink.received.isEmpty)
    }

    func testFailedRefreshAfterFlushIsTreatedAsUnreachable() async {
        sync.flushes = true
        fetcher.results = [.success(StateResponse(policy: .ask, prompt: "stale?")),
                           .failure(EventDeliveryError.transient(reason: "gone"))]
        let result = await makePoller().poll()
        XCTAssertEqual(result.outcome, .unreachable)
        XCTAssertTrue(sink.received.isEmpty) // never prompts from the stale answer
        XCTAssertEqual(sync.failures.count, 1)
    }

    func testFailureAndUnauthorizedAreReported() async {
        fetcher.results = [.failure(EventDeliveryError.transient(reason: "timeout"))]
        let poller = makePoller()
        let failed = await poller.poll()
        XCTAssertEqual(failed.outcome, .unreachable)
        XCTAssertEqual(sync.failures.count, 1)
        XCTAssertTrue(sync.reachableConfigs.isEmpty)

        fetcher.results = [.failure(EventDeliveryError.unauthorized)]
        let halted = await poller.poll()
        XCTAssertEqual(halted.outcome, .halted)
        XCTAssertEqual(sync.failures.count, 2)
        XCTAssertTrue(sync.failures.last?.contains("unauthorized") ?? false)
    }

    func testBackendRetentionReachesTheSyncLayer() async {
        let config = AgentConfig(
            promptCadenceSeconds: 2700, idleThresholdSeconds: 900, awayThresholdSeconds: 1800,
            inputLullSeconds: 5, offlineQueueRetentionSeconds: 3_600, maxClockSkewSeconds: 300,
            workingHours: AgentConfig.defaults.workingHours, timeZone: "America/Chicago")
        fetcher.results = [.success(StateResponse(policy: .quiet, configVersion: "v2", config: config))]
        _ = await makePoller().poll()
        XCTAssertEqual(sync.reachableConfigs.first?.offlineQueueRetentionSeconds, 3_600)
    }

    func testPromptCenterReportsAcceptedAnswersToTheOfflineTimer() async {
        let center = PromptCenter(notifier: FakeNotifier(), answerer: FakeAnswerer(),
                                  now: { Date(timeIntervalSince1970: 42) })
        var seen: [(PromptAnswer, Date)] = []
        center.onAnswerAccepted = { answer, date in seen.append((answer, date)) }
        _ = await center.receive(PendingPrompt(id: "A", text: "?", policy: .ask,
                                               receivedAt: Date(timeIntervalSince1970: 0)))
        _ = await center.answer(.snooze15)
        XCTAssertEqual(seen.count, 1)
        XCTAssertEqual(seen.first?.0, .snooze15)
        XCTAssertEqual(seen.first?.1, Date(timeIntervalSince1970: 42))
    }
}
