import Foundation

/// Posts check-in answers to `POST /entries` and one-tap replies to
/// `POST /replies`, using the prompt's id as the entry/reply id.
public struct HttpPromptAnswerer: PromptAnswering {
    private let transport: ServiceTransport

    /// Creates an answerer. `session` is injectable for tests.
    public init(baseURL: URL,
                apiKeyProvider: any ApiKeyProviding,
                session: URLSession = .shared) {
        transport = ServiceTransport(
            baseURL: baseURL, apiKeyProvider: apiKeyProvider, session: session)
    }

    private struct EntryBody: Encodable {
        let id: String
        let timestamp: String
        let zone: String
        let notes: String
    }

    private struct ReplyBody: Encodable {
        let id: String
        let kind: String
        let durationMinutes: Int?
        let timestamp: String
        let zone: String
    }

    public func send(_ answer: PromptAnswer, for prompt: PendingPrompt, at date: Date) async throws {
        let timestamp = HeedISO8601.string(from: date)
        let zone = TimeZone.current.identifier
        let encoder = JSONEncoder()
        switch answer {
        case .checkIn(let notes):
            let body = try encoder.encode(EntryBody(
                id: prompt.id, timestamp: timestamp, zone: zone, notes: notes))
            _ = try await transport.perform(method: "POST", path: "entries", body: body)
        case .snooze15:
            let body = try encoder.encode(ReplyBody(
                id: prompt.id, kind: "snooze-15", durationMinutes: nil,
                timestamp: timestamp, zone: zone))
            _ = try await transport.perform(method: "POST", path: "replies", body: body)
        case .inMeeting(let minutes):
            let body = try encoder.encode(ReplyBody(
                id: prompt.id, kind: "in-a-meeting", durationMinutes: minutes,
                timestamp: timestamp, zone: zone))
            _ = try await transport.perform(method: "POST", path: "replies", body: body)
        }
    }
}
