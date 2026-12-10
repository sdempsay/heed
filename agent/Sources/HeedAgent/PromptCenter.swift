import Combine
import Foundation
import os

/// Receives prompts the poller decided are due.
@MainActor
public protocol PromptReceiving: AnyObject, Sendable {
    /// Offers a prompt. Returns true when it became the pending prompt,
    /// false when one is already pending (only one is held at a time).
    func receive(_ prompt: PendingPrompt) async -> Bool
}

/// Surfaces a pending prompt outside the app (native notification).
@MainActor
public protocol PromptNotifying: AnyObject, Sendable {
    /// Posts a notification for the prompt.
    func post(_ prompt: PendingPrompt) async

    /// Removes the notification for an answered prompt.
    func withdraw(promptID: String)
}

/// The result of trying to answer the pending prompt.
public enum AnswerOutcome: Sendable, Equatable {
    /// The service accepted the answer and the prompt was cleared.
    case answered

    /// There is no pending prompt, or it is a different one (stale reply).
    case noMatchingPrompt

    /// The answer was not accepted; the prompt stays pending.
    case rejected(PromptAnswerError)
}

/// Holds at most one pending prompt until it is answered. The menu-bar
/// badge and popover observe it; notifications are driven through the
/// injected notifier. Logic only — no AppKit — so it is unit-testable.
@MainActor
public final class PromptCenter: ObservableObject, PromptReceiving {
    /// The prompt awaiting an answer, if any.
    @Published public private(set) var pending: PendingPrompt?

    /// Why the last answer was not accepted, cleared on the next success or
    /// new prompt.
    @Published public private(set) var lastError: PromptAnswerError?

    /// Text used to prefill the next editable check-in.
    @Published public private(set) var suggestedNotes: String?

    /// Called after a prompt is answered so the caller can refresh `/state`.
    public var onAnswered: (@MainActor () async -> Void)?

    /// Called with the accepted answer and the time it was given, so the
    /// offline prompt timer can restart or hold off.
    public var onAnswerAccepted: (@MainActor (PromptAnswer, Date) async -> Void)?

    private let notifier: any PromptNotifying
    private let answerer: any PromptAnswering
    private let now: @Sendable () -> Date
    private let logger = Logger(subsystem: HeedDefaults.logSubsystem, category: "prompt")

    /// Creates a center. `now` is injectable for tests.
    public init(notifier: any PromptNotifying,
                answerer: any PromptAnswering,
                now: @escaping @Sendable () -> Date = { Date() }) {
        self.notifier = notifier
        self.answerer = answerer
        self.now = now
    }

    public func receive(_ prompt: PendingPrompt) async -> Bool {
        await receive(prompt, initialNotes: nil)
    }

    private func receive(_ prompt: PendingPrompt, initialNotes: String?) async -> Bool {
        guard pending == nil else { return false }
        pending = prompt
        suggestedNotes = initialNotes ?? prompt.initialNotes
        lastError = nil
        await notifier.post(prompt)
        return true
    }

    /// Creates a user-requested check-in without consulting prompt policy,
    /// working hours, presence, or idle state. The normal answer path then
    /// submits it as an entry.
    @discardableResult
    public func forceCheckIn(latestCheckIn: String? = nil) async -> Bool {
        await receive(PendingPrompt(
            text: HeedDefaults.cannedPrompt,
            policy: .ask,
            receivedAt: now()), initialNotes: latestCheckIn)
    }

    /// Answers the pending prompt. When `promptID` is given (notification
    /// replies) it must match the pending prompt, so a reply to an already
    /// answered notification cannot answer a newer prompt.
    public func answer(_ answer: PromptAnswer, promptID: String? = nil) async -> AnswerOutcome {
        guard let prompt = pending, promptID == nil || promptID == prompt.id else {
            return .noMatchingPrompt
        }
        if let invalid = validate(answer) {
            lastError = invalid
            return .rejected(invalid)
        }
        let answeredAt = now()
        do {
            try await answerer.send(answer, for: prompt, at: answeredAt)
        } catch {
            let failure = classify(error)
            lastError = failure
            logger.error("answer not delivered: \(String(describing: failure), privacy: .public)")
            return .rejected(failure)
        }
        guard pending?.id == prompt.id else { return .answered }
        pending = nil
        lastError = nil
        notifier.withdraw(promptID: prompt.id)
        await onAnswerAccepted?(answer, answeredAt)
        await onAnswered?()
        return .answered
    }

    private func validate(_ answer: PromptAnswer) -> PromptAnswerError? {
        switch answer {
        case .checkIn(let notes):
            return notes.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? .emptyNotes : nil
        case .inMeeting(let minutes):
            return PromptAnswer.meetingDurations.contains(minutes)
                ? nil : .unsupportedMeetingDuration(minutes)
        case .snooze15:
            return nil
        }
    }

    private func classify(_ error: any Error) -> PromptAnswerError {
        switch error {
        case EventDeliveryError.unauthorized:
            return .unauthorized
        case EventDeliveryError.permanent(let statusCode, _):
            return .rejectedByService(statusCode: statusCode)
        case EventDeliveryError.transient(let reason):
            return .unreachable(reason: reason)
        case is ApiKeyError:
            return .apiKeyUnavailable
        default:
            return .unreachable(reason: error.localizedDescription)
        }
    }
}
