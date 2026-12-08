import Foundation

/// Fixed endpoint and default values from HTTP-CONTRACT.md, kept in one
/// place so the agent and the contract cannot drift silently.
public enum HeedDefaults {
    /// Studio service base URL (single-user LAN contract).
    public static let serviceBaseURLString = "http://10.6.66.221:18765"

    /// Idle time past which presence flips to idle (FR-1 default: 15 minutes).
    public static let idleThresholdSeconds: Double = 900

    /// How often the monitor re-checks idle time while running.
    public static let tickIntervalSeconds: Double = 30

    /// OSLog subsystem for the agent.
    public static let logSubsystem = "org.dempsay.heed.agent"
}
