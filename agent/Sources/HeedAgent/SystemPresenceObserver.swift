import AppKit
import Foundation

/// Bridges macOS system notifications into the presence monitor:
/// screen lock/unlock via the distributed screenlock notices and
/// sleep/wake via NSWorkspace. Neither path needs Accessibility
/// permission, so sensing works on a fresh install.
public final class SystemPresenceObserver {
    private let monitor: PresenceMonitor
    private var distributedTokens: [NSObjectProtocol] = []
    private var workspaceTokens: [NSObjectProtocol] = []

    /// Creates an observer bound to a monitor.
    public init(monitor: PresenceMonitor) {
        self.monitor = monitor
    }

    /// Registers all system notifications. Call once, from the main thread.
    public func start() {
        let distributed = DistributedNotificationCenter.default()
        distributedTokens.append(distributed.addObserver(
            forName: Notification.Name("com_apple_screenlock_screenIsLocked"),
            object: nil, queue: .main
        ) { [monitor] _ in
            Task { await monitor.screenLocked() }
        })
        distributedTokens.append(distributed.addObserver(
            forName: Notification.Name("com_apple_screenlock_screenIsUnlocked"),
            object: nil, queue: .main
        ) { [monitor] _ in
            Task { await monitor.screenUnlocked() }
        })

        let workspace = NSWorkspace.shared.notificationCenter
        workspaceTokens.append(workspace.addObserver(
            forName: NSWorkspace.willSleepNotification, object: nil, queue: .main
        ) { [monitor] _ in
            Task { await monitor.systemSleep() }
        })
        workspaceTokens.append(workspace.addObserver(
            forName: NSWorkspace.didWakeNotification, object: nil, queue: .main
        ) { [monitor] _ in
            Task { await monitor.systemWoke() }
        })
    }

    deinit {
        for token in distributedTokens {
            DistributedNotificationCenter.default().removeObserver(token)
        }
        for token in workspaceTokens {
            NSWorkspace.shared.notificationCenter.removeObserver(token)
        }
    }
}
