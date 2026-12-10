import Foundation

/// A prompt waiting for an answer. Its `id` is a client-generated UUID that
/// doubles as the entry/reply id when answered, so a retried answer
/// deduplicates on the service instead of double-counting.
public struct PendingPrompt: Sendable, Equatable, Identifiable {
    public let id: String
    public let text: String
    public let policy: PromptPolicy
    public let awayWindow: AwayWindow?
    public let receivedAt: Date
    public let initialNotes: String?

    public init(id: String = UUID().uuidString.uppercased(),
                text: String,
                policy: PromptPolicy,
                awayWindow: AwayWindow? = nil,
                receivedAt: Date,
                initialNotes: String? = nil) {
        self.id = id
        self.text = text
        self.policy = policy
        self.awayWindow = awayWindow
        self.receivedAt = receivedAt
        self.initialNotes = initialNotes
    }
}

/// How the user answers a prompt.
public enum PromptAnswer: Sendable, Equatable {
    /// Free-text check-in, sent as `notes` on `POST /entries`.
    case checkIn(notes: String)

    /// One-tap snooze, sent as a `snooze-15` reply.
    case snooze15

    /// One-tap meeting suppression for one of `meetingDurations` minutes.
    case inMeeting(durationMinutes: Int)

    /// The meeting durations the contract allows, in minutes.
    public static let meetingDurations = [15, 30, 45, 60, 75, 90, 105, 120]
}

/// Why an answer was not accepted; the prompt stays pending.
public enum PromptAnswerError: Error, Sendable, Equatable {
    /// A check-in with no text; the user must type something.
    case emptyNotes

    /// A meeting duration outside the contract's list.
    case unsupportedMeetingDuration(Int)

    /// The service rejected the API key (401).
    case unauthorized

    /// The service permanently rejected the payload (400).
    case rejectedByService(statusCode: Int)

    /// The API key could not be read.
    case apiKeyUnavailable

    /// The service could not be reached or failed transiently.
    case unreachable(reason: String)
}

/// Delivers a user's answer to the service.
public protocol PromptAnswering: Sendable {
    /// Sends one answer. Throws `EventDeliveryError` or `ApiKeyError`.
    func send(_ answer: PromptAnswer, for prompt: PendingPrompt, at date: Date) async throws
}
