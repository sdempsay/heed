import Foundation

/// Why a due-looking policy did not turn into a prompt.
public enum PromptSuppression: Sendable, Equatable {
    /// The service said `quiet` (or an unknown policy, treated as quiet).
    case quiet

    /// The presence monitor reports the machine is idle or locked.
    case presenceNotActive(PresenceMonitor.State)

    /// Idle time has reached the configured threshold (FR-1), even if the
    /// monitor's periodic tick has not flipped to idle yet.
    case idleBeyondThreshold(idleSeconds: Double)
}

/// The gate's verdict for one `/state` answer.
public enum PromptGateDecision: Sendable, Equatable {
    case prompt(policy: PromptPolicy, text: String, awayWindow: AwayWindow?)
    case suppress(PromptSuppression)
}

/// Decides whether a `/state` answer becomes a prompt: only `ask` or
/// `away-recovery` while the machine is active (FR-1). Pure and
/// synchronous so every branch is unit-testable.
public enum PromptGate {
    /// Evaluates one state answer against current presence.
    /// - Parameters:
    ///   - state: the `/state` response.
    ///   - presence: the presence monitor's current state.
    ///   - idleSeconds: current seconds since last input.
    ///   - idleThresholdSeconds: configured idle threshold.
    public static func evaluate(state: StateResponse,
                                presence: PresenceMonitor.State,
                                idleSeconds: Double,
                                idleThresholdSeconds: Double) -> PromptGateDecision {
        let canned: String
        switch state.policy {
        case .quiet:
            return .suppress(.quiet)
        case .ask:
            canned = HeedDefaults.cannedPrompt
        case .awayRecovery:
            canned = HeedDefaults.cannedRecoveryPrompt
        }
        guard presence == .active else {
            return .suppress(.presenceNotActive(presence))
        }
        guard idleSeconds < idleThresholdSeconds else {
            return .suppress(.idleBeyondThreshold(idleSeconds: idleSeconds))
        }
        let text = state.prompt.flatMap { $0.isEmpty ? nil : $0 } ?? canned
        return .prompt(policy: state.policy, text: text, awayWindow: state.awayWindow)
    }
}
