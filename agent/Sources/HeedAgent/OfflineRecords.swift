import Foundation

/// A check-in entry in the `POST /entries` wire format. The same shape is
/// persisted in the offline queue, so a queued entry is re-sent exactly as
/// it was first built (id, UTC timestamp, and zone are fixed at answer
/// time). Optional contract fields the agent does not collect are omitted.
public struct EntryRecord: Codable, Sendable, Equatable {
    public let id: String
    public let timestamp: Date
    public let zone: String
    public let notes: String

    public init(id: String, timestamp: Date, zone: String, notes: String) {
        self.id = id
        self.timestamp = timestamp
        self.zone = zone
        self.notes = notes
    }

    private enum CodingKeys: String, CodingKey {
        case id, timestamp, zone, notes
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        timestamp = try HeedISO8601.decodeUTC(container, key: .timestamp)
        zone = try container.decode(String.self, forKey: .zone)
        notes = try container.decode(String.self, forKey: .notes)
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(id, forKey: .id)
        try HeedISO8601.encodeUTC(timestamp, to: &container, key: .timestamp)
        try container.encode(zone, forKey: .zone)
        try container.encode(notes, forKey: .notes)
    }
}

/// The `kind` values of `POST /replies`.
public enum ReplyKind: String, Codable, Sendable {
    case snooze15 = "snooze-15"
    case inMeeting = "in-a-meeting"
}

/// A one-tap reply in the `POST /replies` wire format; also the persisted
/// queue shape. `durationMinutes` is present only for `in-a-meeting`.
public struct ReplyRecord: Codable, Sendable, Equatable {
    public let id: String
    public let kind: ReplyKind
    public let durationMinutes: Int?
    public let timestamp: Date
    public let zone: String

    public init(id: String, kind: ReplyKind, durationMinutes: Int?, timestamp: Date, zone: String) {
        self.id = id
        self.kind = kind
        self.durationMinutes = durationMinutes
        self.timestamp = timestamp
        self.zone = zone
    }

    private enum CodingKeys: String, CodingKey {
        case id, kind, durationMinutes, timestamp, zone
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        kind = try container.decode(ReplyKind.self, forKey: .kind)
        durationMinutes = try container.decodeIfPresent(Int.self, forKey: .durationMinutes)
        timestamp = try HeedISO8601.decodeUTC(container, key: .timestamp)
        zone = try container.decode(String.self, forKey: .zone)
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(id, forKey: .id)
        try container.encode(kind, forKey: .kind)
        try container.encodeIfPresent(durationMinutes, forKey: .durationMinutes)
        try HeedISO8601.encodeUTC(timestamp, to: &container, key: .timestamp)
        try container.encode(zone, forKey: .zone)
    }
}

/// What a user's answer becomes on the wire.
public enum AnswerRecord: Sendable, Equatable {
    case entry(EntryRecord)
    case reply(ReplyRecord)
}

extension PromptAnswer {
    /// Builds the wire record for this answer, fixing id, UTC timestamp, and
    /// zone now so a later retry or queue flush sends identical data.
    public func record(id: String, at date: Date, zone: String) -> AnswerRecord {
        switch self {
        case .checkIn(let notes):
            return .entry(EntryRecord(id: id, timestamp: date, zone: zone, notes: notes))
        case .snooze15:
            return .reply(ReplyRecord(
                id: id, kind: .snooze15, durationMinutes: nil, timestamp: date, zone: zone))
        case .inMeeting(let minutes):
            return .reply(ReplyRecord(
                id: id, kind: .inMeeting, durationMinutes: minutes, timestamp: date, zone: zone))
        }
    }
}

/// Delivers entries and replies to the service, one request each.
public protocol QueueDelivering: Sendable {
    /// Posts one entry to `POST /entries`. Throws `EventDeliveryError` or
    /// `ApiKeyError`.
    func deliver(entry: EntryRecord) async throws

    /// Posts one reply to `POST /replies`. Throws `EventDeliveryError` or
    /// `ApiKeyError`.
    func deliver(reply: ReplyRecord) async throws
}
