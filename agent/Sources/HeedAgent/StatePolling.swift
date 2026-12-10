import Foundation
import os

/// Fetches the current prompt policy from the service.
public protocol StateFetching: Sendable {
    /// Calls `GET /state`, sending `knownConfigVersion` (when known) so the
    /// service can omit an unchanged `config`. Throws `EventDeliveryError`
    /// (or `ApiKeyError` when the key cannot be read).
    func fetchState(knownConfigVersion: String?) async throws -> StateResponse
}

/// Calls `GET /state` over HTTP with the shared API key.
public struct HttpStateFetcher: StateFetching {
    private let transport: ServiceTransport

    /// Creates a fetcher. `session` is injectable for tests.
    public init(baseURL: URL,
                apiKeyProvider: any ApiKeyProviding,
                session: URLSession = .shared) {
        transport = ServiceTransport(
            baseURL: baseURL, apiKeyProvider: apiKeyProvider, session: session)
    }

    public func fetchState(knownConfigVersion: String?) async throws -> StateResponse {
        var headers: [String: String] = [:]
        if let knownConfigVersion {
            headers["X-Heed-Config-Version"] = knownConfigVersion
        }
        let data = try await transport.perform(method: "GET", path: "state", headers: headers)
        do {
            return try JSONDecoder().decode(StateResponse.self, from: data)
        } catch {
            throw EventDeliveryError.transient(
                reason: "200 response body was not a valid state: \(error.localizedDescription)")
        }
    }
}

/// Reads the presence monitor's current state.
public protocol PresenceReading: Sendable {
    /// The state the monitor currently believes in.
    func presenceState() async -> PresenceMonitor.State
}

extension PresenceMonitor: PresenceReading {
    public func presenceState() -> State { state }
}

/// Schedules the next `GET /state`: the documented poll interval while the
/// service answers, exponential backoff with jitter (doubling from the
/// start delay up to the maximum) while it does not.
public struct PollBackoff: Sendable {
    private let pollInterval: Double
    private let backoffStart: Double
    private let backoffMax: Double
    private let jitter: @Sendable () -> Double
    private var failures = 0

    /// Creates a schedule. `jitter` returns a value in 0..<1 and is
    /// injectable for tests; 0.5 means no offset. The applied offset is at
    /// most ±10% of the delay.
    public init(pollInterval: Double = HeedDefaults.statePollIntervalSeconds,
                backoffStart: Double = HeedDefaults.stateBackoffStartSeconds,
                backoffMax: Double = HeedDefaults.stateBackoffMaxSeconds,
                jitter: @escaping @Sendable () -> Double = { Double.random(in: 0..<1) }) {
        self.pollInterval = pollInterval
        self.backoffStart = backoffStart
        self.backoffMax = backoffMax
        self.jitter = jitter
    }

    /// Consecutive failed polls so far.
    public var consecutiveFailures: Int { failures }

    /// Records a successful poll and returns the delay before the next one.
    public mutating func recordSuccess() -> Double {
        failures = 0
        return pollInterval
    }

    /// Records a failed poll and returns the backoff delay before the next
    /// attempt: start, 2x, 4x, ... capped at the maximum.
    public mutating func recordFailure() -> Double {
        failures += 1
        let exponent = Double(min(failures - 1, 30))
        let base = min(backoffStart * pow(2, exponent), backoffMax)
        let offset = 0.1 * (2 * jitter() - 1)
        return min(base * (1 + offset), backoffMax)
    }
}

/// Polls `GET /state`, applies and caches backend configuration, gates the
/// answer on presence, and hands due prompts to the prompt center.
public actor StatePoller {
    /// What one poll did.
    public enum Outcome: Sendable, Equatable {
        /// A new prompt became pending.
        case prompted(PromptPolicy)
        /// A prompt was due but one is already pending.
        case alreadyPending
        /// No prompt, with the reason.
        case suppressed(PromptSuppression)
        /// The service could not be reached; backing off.
        case unreachable
        /// The API key was rejected; polling has stopped.
        case halted
    }

    /// The outcome and how long to wait before the next poll.
    public struct Result: Sendable, Equatable {
        public let outcome: Outcome
        public let nextDelaySeconds: Double
    }

    private let fetcher: any StateFetching
    private let configStore: any ConfigStoring
    private let presence: any PresenceReading
    private let idle: any IdleTimeProviding
    private let sink: any PromptReceiving
    private let sync: (any SyncReporting)?
    private let now: @Sendable () -> Date
    private let sleep: @Sendable (Double) async throws -> Void
    private let logger = Logger(subsystem: HeedDefaults.logSubsystem, category: "state")

    private var backoff: PollBackoff
    private var halted = false
    private var appliedConfig: AgentConfig
    private var appliedVersion: String?

    /// Creates a poller, loading the cached configuration (or built-in
    /// defaults when there is none or it is unreadable). `sync`, when given,
    /// hears about reachability and flushes the offline queue on reconnect.
    /// The clock and sleeper are injectable for tests.
    public init(fetcher: any StateFetching,
                configStore: any ConfigStoring,
                presence: any PresenceReading,
                idle: any IdleTimeProviding,
                sink: any PromptReceiving,
                sync: (any SyncReporting)? = nil,
                backoff: PollBackoff = PollBackoff(),
                now: @escaping @Sendable () -> Date = { Date() },
                sleep: @escaping @Sendable (Double) async throws -> Void = {
                    try await Task.sleep(nanoseconds: UInt64($0 * 1_000_000_000))
                }) {
        self.fetcher = fetcher
        self.configStore = configStore
        self.presence = presence
        self.idle = idle
        self.sink = sink
        self.sync = sync
        self.backoff = backoff
        self.now = now
        self.sleep = sleep

        var config = AgentConfig.defaults
        var version: String?
        do {
            if let cached = try configStore.load() {
                config = cached.config
                version = cached.configVersion
            }
        } catch {
            Logger(subsystem: HeedDefaults.logSubsystem, category: "state")
                .error("config cache unreadable, using defaults: \(error.localizedDescription, privacy: .public)")
        }
        self.appliedConfig = config
        self.appliedVersion = version
    }

    /// The configuration currently in force (cache, backend, or defaults).
    public var config: AgentConfig { appliedConfig }

    /// The backend config version currently applied, if any.
    public var configVersion: String? { appliedVersion }

    /// True once the service rejected the API key and polling has stopped.
    public var isHalted: Bool { halted }

    /// Polls once and reports what happened and when to poll next.
    public func poll() async -> Result {
        guard !halted else { return Result(outcome: .halted, nextDelaySeconds: 0) }
        let state: StateResponse
        do {
            var fetched = try await fetcher.fetchState(knownConfigVersion: appliedVersion)
            applyConfiguration(from: fetched)
            // On reconnect the offline queue is flushed first; the contract
            // then wants a fresh /state, since the flushed entries and
            // replies change the policy.
            if let sync, await sync.stateReachable(config: appliedConfig) {
                fetched = try await fetcher.fetchState(knownConfigVersion: appliedVersion)
                applyConfiguration(from: fetched)
            }
            state = fetched
        } catch EventDeliveryError.unauthorized {
            halted = true
            logger.warning("API key rejected (401); state polling halted")
            await sync?.stateFailed(EventDeliveryError.unauthorized)
            return Result(outcome: .halted, nextDelaySeconds: 0)
        } catch {
            let delay = backoff.recordFailure()
            logger.error("state poll failed (retry in \(delay, privacy: .public)s): \(error.localizedDescription, privacy: .public)")
            await sync?.stateFailed(error)
            return Result(outcome: .unreachable, nextDelaySeconds: delay)
        }
        let delay = backoff.recordSuccess()

        let presenceState = await presence.presenceState()
        let decision = PromptGate.evaluate(
            state: state,
            presence: presenceState,
            idleSeconds: idle.idleSeconds(),
            idleThresholdSeconds: appliedConfig.idleThresholdSeconds)
        switch decision {
        case .suppress(let reason):
            return Result(outcome: .suppressed(reason), nextDelaySeconds: delay)
        case .prompt(let policy, let text, let awayWindow):
            let prompt = PendingPrompt(
                text: text, policy: policy, awayWindow: awayWindow, receivedAt: now(),
                initialNotes: state.latestCheckIn)
            let accepted = await sink.receive(prompt)
            return Result(outcome: accepted ? .prompted(policy) : .alreadyPending,
                          nextDelaySeconds: delay)
        }
    }

    /// Polls until cancelled or the API key is rejected, sleeping the
    /// computed delay between polls.
    public func run() async {
        while !Task.isCancelled {
            let result = await poll()
            if result.outcome == .halted { return }
            do {
                try await sleep(result.nextDelaySeconds)
            } catch {
                // Cancelled while sleeping: shutdown, leave the loop.
                return
            }
        }
    }

    /// Applies a changed backend configuration and caches it. A response
    /// that carries no `config` (unchanged version) leaves the current
    /// configuration alone.
    private func applyConfiguration(from state: StateResponse) {
        guard let version = state.configVersion,
              let config = state.config,
              version != appliedVersion || config != appliedConfig else { return }
        appliedConfig = config
        appliedVersion = version
        do {
            try configStore.save(CachedConfig(configVersion: version, config: config))
        } catch {
            logger.error("config cache not saved: \(error.localizedDescription, privacy: .public)")
        }
    }
}
