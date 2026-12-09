import Foundation
import os
import UserNotifications

/// Shows prompts as native notifications with a quick-reply text field and a
/// snooze button. Needs an app bundle: `UNUserNotificationCenter` aborts in a
/// bare command-line binary, so outside a `.app` this degrades to a no-op and
/// the menu-bar badge and popover carry the prompt alone.
@MainActor
public final class UserNotificationPrompter: NSObject, PromptNotifying {
    private static let categoryID = "org.dempsay.heed.prompt"
    private static let replyActionID = "reply"
    private static let snoozeActionID = "snooze-15"

    /// Called with the user's answer and the prompt id it was made on.
    public var onAnswer: (@MainActor (PromptAnswer, String) async -> Void)?

    /// Called when the user clicks the notification body.
    public var onOpen: (@MainActor () -> Void)?

    private let isBundled: Bool
    private var authorized = false
    private let logger = Logger(subsystem: HeedDefaults.logSubsystem, category: "notifications")

    /// Creates a prompter; `isBundled` defaults to whether the process runs
    /// from an `.app` bundle.
    public init(isBundled: Bool = Bundle.main.bundleURL.pathExtension == "app") {
        self.isBundled = isBundled
        super.init()
    }

    /// Registers the reply category and requests permission once. A denial
    /// leaves notifications off without affecting the menu-bar fallback.
    public func start() async {
        guard isBundled else {
            logger.notice("not running from an app bundle; notifications disabled")
            return
        }
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        let reply = UNTextInputNotificationAction(
            identifier: Self.replyActionID, title: "Reply",
            options: [], textInputButtonTitle: "Send",
            textInputPlaceholder: "What are you working on?")
        let snooze = UNNotificationAction(
            identifier: Self.snoozeActionID, title: "Snooze 15", options: [])
        center.setNotificationCategories([UNNotificationCategory(
            identifier: Self.categoryID, actions: [reply, snooze],
            intentIdentifiers: [], options: [])])
        do {
            authorized = try await center.requestAuthorization(options: [.alert, .sound])
        } catch {
            logger.error("notification permission request failed: \(error.localizedDescription, privacy: .public)")
        }
        if !authorized {
            logger.notice("notification permission denied; using menu-bar prompt only")
        }
    }

    public func post(_ prompt: PendingPrompt) async {
        guard isBundled, authorized else { return }
        let content = UNMutableNotificationContent()
        content.title = prompt.policy == .awayRecovery ? "Welcome back" : "Heed check-in"
        content.body = prompt.text
        content.categoryIdentifier = Self.categoryID
        content.sound = .default
        let request = UNNotificationRequest(identifier: prompt.id, content: content, trigger: nil)
        do {
            try await UNUserNotificationCenter.current().add(request)
        } catch {
            logger.error("notification not posted: \(error.localizedDescription, privacy: .public)")
        }
    }

    public func withdraw(promptID: String) {
        guard isBundled else { return }
        let center = UNUserNotificationCenter.current()
        center.removeDeliveredNotifications(withIdentifiers: [promptID])
        center.removePendingNotificationRequests(withIdentifiers: [promptID])
    }

    private func handle(actionID: String, text: String?, promptID: String) async {
        switch actionID {
        case Self.replyActionID:
            if let text {
                await onAnswer?(.checkIn(notes: text), promptID)
            }
        case Self.snoozeActionID:
            await onAnswer?(.snooze15, promptID)
        default:
            onOpen?()
        }
    }
}

extension UserNotificationPrompter: UNUserNotificationCenterDelegate {
    /// Show the banner even while the agent is the foreground app.
    nonisolated public func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .sound]
    }

    nonisolated public func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        let actionID = response.actionIdentifier
        let promptID = response.notification.request.identifier
        let text = (response as? UNTextInputNotificationResponse)?.userText
        await handle(actionID: actionID, text: text, promptID: promptID)
    }
}
