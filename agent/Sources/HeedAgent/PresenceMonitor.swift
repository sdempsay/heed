import Foundation
import os

/// Watches user presence and turns it into presence events. All sensing
/// decisions live in this actor so they are unit-testable with fake idle
/// time and a fake sender; the executable only wires real sources in.
public actor PresenceMonitor {
    /// The presence states the monitor tracks. `locked` suppresses idle
    /// polling entirely; the wire also carries `woke`, which is an event
    /// rather than a state.
    public enum State: String, Sendable {
        case active
        case idle
        case locked
    }

    private let idleProvider: any IdleTimeProviding
    private let idleThresholdSeconds: Double
    private let sender: any EventSending
    private let now: @Sendable () -> Date
    private let logger = Logger(subsystem: HeedDefaults.logSubsystem, category: "presence")

    private var currentState: State = .active
    private var halted = false

    /// Creates a monitor. `now` and the sensors are injectable for tests.
    public init(idleProvider: any IdleTimeProviding,
                idleThresholdSeconds: Double = HeedDefaults.idleThresholdSeconds,
                sender: any EventSending,
                now: @escaping @Sendable () -> Date = { Date() }) {
        self.idleProvider = idleProvider
        self.idleThresholdSeconds = idleThresholdSeconds
        self.sender = sender
        self.now = now
    }

    /// The state the monitor currently believes in.
    public var state: State { currentState }

    /// True once the service rejected the API key and sync has stopped.
    public var isHalted: Bool { halted }

    /// Emits an anchor event for the state implied by current idle time so
    /// the service knows where presence stands when the agent starts.
    public func start() async {
        let isIdle = idleProvider.idleSeconds() >= idleThresholdSeconds
        currentState = isIdle ? .idle : .active
        await emit(type: isIdle ? .idle : .active)
    }

    /// Periodic re-check: emits idle once idle time crosses the threshold
    /// and active on return. Does nothing while the screen is locked.
    public func tick() async {
        guard !halted, currentState != .locked else { return }
        let idle = idleProvider.idleSeconds()
        if idle >= idleThresholdSeconds {
            guard currentState != .idle else { return }
            currentState = .idle
            await emit(type: .idle)
        } else if currentState == .idle {
            currentState = .active
            await emit(type: .active)
        }
    }

    /// Emits locked when the screen locks; a repeated lock while already
    /// locked is deduped.
    public func screenLocked() async {
        guard !halted, currentState != .locked else { return }
        currentState = .locked
        await emit(type: .locked)
    }

    /// Emits active or idle per current idle time when the screen unlocks;
    /// a no-op when the screen was not locked.
    public func screenUnlocked() async {
        guard !halted, currentState == .locked else { return }
        let isIdle = idleProvider.idleSeconds() >= idleThresholdSeconds
        currentState = isIdle ? .idle : .active
        await emit(type: isIdle ? .idle : .active)
    }

    /// Emits woke when the system wakes from sleep. A locked screen stays
    /// locked; otherwise presence returns to active.
    public func systemWoke() async {
        guard !halted else { return }
        await emit(type: .woke)
        if currentState != .locked {
            currentState = .active
        }
    }

    /// System sleep has no wire event type; it is recorded only so the log
    /// explains any gap in events.
    public func systemSleep() {
        logger.debug("system will sleep; no wire event for sleep")
    }

    /// Sends one event immediately, logging (not throwing) delivery
    /// failures so sensing continues; halting on 401 follows the contract.
    private func emit(type: PresenceEventType) async {
        let event = PresenceEvent(type: type, timestamp: now())
        do {
            _ = try await sender.send(events: [event])
            logger.debug("emitted \(type.rawValue, privacy: .public) event")
        } catch {
            if case EventDeliveryError.unauthorized = error {
                halted = true
                logger.warning("API key rejected (401); presence sync halted")
            } else {
                logger.error("presence event delivery failed: \(error.localizedDescription, privacy: .public)")
            }
        }
    }
}
