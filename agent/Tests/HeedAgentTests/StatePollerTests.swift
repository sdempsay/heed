import Foundation
import XCTest
@testable import HeedAgent

final class FakeStateFetcher: StateFetching, @unchecked Sendable {
    var results: [Result<StateResponse, any Error>] = []
    private(set) var requestedVersions: [String?] = []

    func fetchState(knownConfigVersion: String?) async throws -> StateResponse {
        requestedVersions.append(knownConfigVersion)
        guard !results.isEmpty else { throw EventDeliveryError.transient(reason: "no canned result") }
        return try results.removeFirst().get()
    }
}

final class FakeConfigStore: ConfigStoring, @unchecked Sendable {
    var cached: CachedConfig?
    var loadError: (any Error)?
    private(set) var saved: [CachedConfig] = []

    func load() throws -> CachedConfig? {
        if let loadError { throw loadError }
        return cached
    }

    func save(_ cached: CachedConfig) throws {
        saved.append(cached)
        self.cached = cached
    }
}

final class FakePresence: PresenceReading, @unchecked Sendable {
    var state: PresenceMonitor.State = .active

    func presenceState() async -> PresenceMonitor.State { state }
}

@MainActor
final class FakeSink: PromptReceiving {
    var accept = true
    private(set) var received: [PendingPrompt] = []

    func receive(_ prompt: PendingPrompt) async -> Bool {
        received.append(prompt)
        return accept
    }
}

final class SleepRecorder: @unchecked Sendable {
    private(set) var delays: [Double] = []
    var task: Task<Void, Never>?
    var cancelAfter = 3

    func sleep(_ seconds: Double) async throws {
        delays.append(seconds)
        if delays.count >= cancelAfter { task?.cancel() }
        try Task.checkCancellation()
    }
}

@MainActor
final class StatePollerTests: XCTestCase {
    private let fetcher = FakeStateFetcher()
    private let store = FakeConfigStore()
    private let presence = FakePresence()
    private let idle = FakeIdleTimeProvider(seconds: 5)
    private let sink = FakeSink()
    private let fixedNow = Date(timeIntervalSince1970: 1_765_200_000)

    private func makePoller(sleep: @escaping @Sendable (Double) async throws -> Void = { _ in }) -> StatePoller {
        StatePoller(fetcher: fetcher, configStore: store, presence: presence, idle: idle,
                    sink: sink, backoff: PollBackoff(jitter: { 0.5 }),
                    now: { [fixedNow] in fixedNow }, sleep: sleep)
    }

    func testAskWhileActiveDeliversPromptAndPollsAtDocumentedInterval() async {
        fetcher.results = [.success(StateResponse(policy: .ask, prompt: "Doing what?"))]
        let result = await makePoller().poll()
        XCTAssertEqual(result.outcome, .prompted(.ask))
        XCTAssertEqual(result.nextDelaySeconds, 60)
        XCTAssertEqual(sink.received.map(\.text), ["Doing what?"])
        XCTAssertEqual(sink.received.first?.receivedAt, fixedNow)
    }

    func testQuietDeliversNothing() async {
        fetcher.results = [.success(StateResponse(policy: .quiet))]
        let result = await makePoller().poll()
        XCTAssertEqual(result.outcome, .suppressed(.quiet))
        XCTAssertTrue(sink.received.isEmpty)
    }

    func testIdleBeyondConfiguredThresholdSuppresses() async {
        // Backend config lowers the idle threshold to 60 s; 120 s idle suppresses.
        var config = AgentConfig.defaults
        config = AgentConfig(promptCadenceSeconds: config.promptCadenceSeconds,
                             idleThresholdSeconds: 60,
                             awayThresholdSeconds: config.awayThresholdSeconds,
                             inputLullSeconds: config.inputLullSeconds,
                             offlineQueueRetentionSeconds: config.offlineQueueRetentionSeconds,
                             maxClockSkewSeconds: config.maxClockSkewSeconds,
                             workingHours: config.workingHours, timeZone: config.timeZone)
        fetcher.results = [.success(StateResponse(
            policy: .ask, prompt: "?", configVersion: "v1", config: config))]
        idle.seconds = 120
        let result = await makePoller().poll()
        XCTAssertEqual(result.outcome, .suppressed(.idleBeyondThreshold(idleSeconds: 120)))
        XCTAssertTrue(sink.received.isEmpty)
    }

    func testLockedMachineSuppresses() async {
        presence.state = .locked
        fetcher.results = [.success(StateResponse(policy: .awayRecovery, prompt: "?"))]
        let result = await makePoller().poll()
        XCTAssertEqual(result.outcome, .suppressed(.presenceNotActive(.locked)))
        XCTAssertTrue(sink.received.isEmpty)
    }

    func testSuppressedPromptIsOfferedOnceMachineIsActiveAgain() async {
        let poller = makePoller()
        fetcher.results = [.success(StateResponse(policy: .ask, prompt: "?")),
                           .success(StateResponse(policy: .ask, prompt: "?"))]
        idle.seconds = 2_000
        let first = await poller.poll()
        XCTAssertEqual(first.outcome, .suppressed(.idleBeyondThreshold(idleSeconds: 2_000)))
        idle.seconds = 1
        let second = await poller.poll()
        XCTAssertEqual(second.outcome, .prompted(.ask))
        XCTAssertEqual(sink.received.count, 1)
    }

    func testDueWhilePendingReportsAlreadyPending() async {
        sink.accept = false
        fetcher.results = [.success(StateResponse(policy: .ask, prompt: "?"))]
        let result = await makePoller().poll()
        XCTAssertEqual(result.outcome, .alreadyPending)
    }

    func testBackendConfigIsAppliedCachedAndVersionSentNextTime() async {
        let config = AgentConfig(
            promptCadenceSeconds: 1, idleThresholdSeconds: 300, awayThresholdSeconds: 2,
            inputLullSeconds: 3, offlineQueueRetentionSeconds: 4, maxClockSkewSeconds: 5,
            workingHours: [], timeZone: "UTC")
        fetcher.results = [
            .success(StateResponse(policy: .quiet, configVersion: "v1", config: config)),
            .success(StateResponse(policy: .quiet, configVersion: "v1")), // unchanged: no config
        ]
        let poller = makePoller()
        _ = await poller.poll()
        _ = await poller.poll()
        XCTAssertEqual(store.saved, [CachedConfig(configVersion: "v1", config: config)])
        XCTAssertEqual(fetcher.requestedVersions, [nil, "v1"])
        let applied = await poller.config
        XCTAssertEqual(applied, config)
    }

    func testCachedConfigIsUsedOfflineAndVersionSentOnFirstPoll() async {
        let config = AgentConfig(
            promptCadenceSeconds: 1, idleThresholdSeconds: 300, awayThresholdSeconds: 2,
            inputLullSeconds: 3, offlineQueueRetentionSeconds: 4, maxClockSkewSeconds: 5,
            workingHours: [], timeZone: "UTC")
        store.cached = CachedConfig(configVersion: "cached-v", config: config)
        fetcher.results = [.failure(EventDeliveryError.transient(reason: "down"))]
        let poller = makePoller()
        let result = await poller.poll()
        XCTAssertEqual(result.outcome, .unreachable)
        XCTAssertEqual(fetcher.requestedVersions, ["cached-v"])
        let applied = await poller.config
        XCTAssertEqual(applied, config)
    }

    func testNoCacheOrUnreadableCacheFallsBackToDefaults() async {
        let poller = makePoller()
        let defaults = await poller.config
        XCTAssertEqual(defaults, AgentConfig.defaults)

        store.loadError = ConfigStoreError.unreadable(path: "p", underlying: URLError(.cannotParseResponse))
        let damaged = makePoller()
        let fallback = await damaged.config
        XCTAssertEqual(fallback, AgentConfig.defaults)
        let version = await damaged.configVersion
        XCTAssertNil(version)
    }

    func testBackoffDoublesFromStartToCapThenResetsOnSuccess() async {
        fetcher.results = Array(repeating: .failure(EventDeliveryError.transient(reason: "down")), count: 6)
            + [.success(StateResponse(policy: .quiet))]
        let poller = makePoller()
        var delays: [Double] = []
        for _ in 0..<6 {
            let result = await poller.poll()
            XCTAssertEqual(result.outcome, .unreachable)
            delays.append(result.nextDelaySeconds)
        }
        XCTAssertEqual(delays, [60, 120, 240, 480, 600, 600])
        let recovered = await poller.poll()
        XCTAssertEqual(recovered.nextDelaySeconds, 60)
    }

    func testUnauthorizedHaltsPolling() async {
        fetcher.results = [.failure(EventDeliveryError.unauthorized)]
        let poller = makePoller()
        let first = await poller.poll()
        XCTAssertEqual(first.outcome, .halted)
        let halted = await poller.isHalted
        XCTAssertTrue(halted)
        let second = await poller.poll()
        XCTAssertEqual(second.outcome, .halted)
        XCTAssertEqual(fetcher.requestedVersions.count, 1)
    }

    func testRunSleepsComputedDelaysUntilCancelled() async {
        fetcher.results = [.failure(EventDeliveryError.transient(reason: "down")),
                           .failure(EventDeliveryError.transient(reason: "down")),
                           .success(StateResponse(policy: .quiet))]
        let recorder = SleepRecorder()
        let poller = makePoller(sleep: { try await recorder.sleep($0) })
        let task = Task { await poller.run() }
        recorder.task = task
        await task.value
        XCTAssertEqual(recorder.delays, [60, 120, 60])
    }

    func testRunStopsWhenKeyIsRejected() async {
        fetcher.results = [.failure(EventDeliveryError.unauthorized)]
        let recorder = SleepRecorder()
        let poller = makePoller(sleep: { try await recorder.sleep($0) })
        await poller.run()
        XCTAssertTrue(recorder.delays.isEmpty)
    }
}

final class PollBackoffTests: XCTestCase {
    func testJitterStaysWithinTenPercentAndNeverExceedsMax() {
        var low = PollBackoff(jitter: { 0 })
        XCTAssertEqual(low.recordFailure(), 54, accuracy: 0.001)
        var high = PollBackoff(jitter: { 0.999999 })
        XCTAssertEqual(high.recordFailure(), 66, accuracy: 0.01)
        for _ in 0..<10 { _ = high.recordFailure() }
        XCTAssertEqual(high.recordFailure(), 600, accuracy: 0.001)
    }

    func testSuccessResetsFailureCount() {
        var backoff = PollBackoff(jitter: { 0.5 })
        _ = backoff.recordFailure()
        _ = backoff.recordFailure()
        XCTAssertEqual(backoff.consecutiveFailures, 2)
        XCTAssertEqual(backoff.recordSuccess(), 60)
        XCTAssertEqual(backoff.consecutiveFailures, 0)
    }
}
