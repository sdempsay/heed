import CoreGraphics
import Foundation

/// How long the user has been inactive; abstracted so the monitor is
/// testable without real input events.
public protocol IdleTimeProviding: Sendable {
    /// Seconds since the last keyboard or mouse input.
    func idleSeconds() -> Double
}

/// Real idle time from the CGEventSource combined session state (keyboard +
/// mouse). Reading system idle time requires no Accessibility permission.
public struct SystemIdleTimeProvider: IdleTimeProviding {
    public init() {}

    public func idleSeconds() -> Double {
        let keyDown = CGEventSource.secondsSinceLastEventType(
            .combinedSessionState, eventType: .keyDown)
        let mouseMoved = CGEventSource.secondsSinceLastEventType(
            .combinedSessionState, eventType: .mouseMoved)
        // Idle is measured from the most recent activity of either kind, so
        // the smaller of the two idle times is the true idle duration.
        return min(Double(keyDown), Double(mouseMoved))
    }
}
