import Foundation

/// Posts check-in answers to `POST /entries` and one-tap replies to
/// `POST /replies`, using the prompt's id as the entry/reply id.
public struct HttpPromptAnswerer: PromptAnswering, QueueDelivering {
    private let transport: ServiceTransport

    /// Creates an answerer. `session` is injectable for tests.
    public init(baseURL: URL,
                apiKeyProvider: any ApiKeyProviding,
                session: URLSession = .shared) {
        transport = ServiceTransport(
            baseURL: baseURL, apiKeyProvider: apiKeyProvider, session: session)
    }

    public func send(_ answer: PromptAnswer, for prompt: PendingPrompt, at date: Date) async throws {
        switch answer.record(id: prompt.id, at: date, zone: TimeZone.current.identifier) {
        case .entry(let entry):
            try await deliver(entry: entry)
        case .reply(let reply):
            try await deliver(reply: reply)
        }
    }

    public func deliver(entry: EntryRecord) async throws {
        _ = try await transport.perform(
            method: "POST", path: "entries", body: try JSONEncoder().encode(entry))
    }

    public func deliver(reply: ReplyRecord) async throws {
        _ = try await transport.perform(
            method: "POST", path: "replies", body: try JSONEncoder().encode(reply))
    }
}
