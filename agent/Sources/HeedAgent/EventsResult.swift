import Foundation

/// The `200` result body of `POST /events` per HTTP-CONTRACT.md: accepted
/// and duplicate event ids, plus one entry per rejected item carrying its
/// array index, id when available, and reason.
public struct EventsResult: Codable, Sendable, Equatable {
    public let accepted: [String]
    public let duplicates: [String]
    public let rejected: [RejectedEvent]

    /// One rejected item from a batch; `id` is absent when the item failed
    /// before its id could be read.
    public struct RejectedEvent: Codable, Sendable, Equatable {
        public let index: Int
        public let id: String?
        public let reason: String
    }

    public init(accepted: [String], duplicates: [String], rejected: [RejectedEvent]) {
        self.accepted = accepted
        self.duplicates = duplicates
        self.rejected = rejected
    }
}
