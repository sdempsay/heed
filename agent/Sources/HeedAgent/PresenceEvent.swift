import Foundation

/// The four presence event types defined by HTTP-CONTRACT.md and the Java
/// wire record; values must match exactly.
public enum PresenceEventType: String, Codable, Sendable, CaseIterable {
    case active
    case idle
    case locked
    case woke
}

/// One presence event in the `/events` wire format: UUID id, type, ISO-8601
/// UTC timestamp, and the IANA zone associated with the client (contract
/// line: "zone is the IANA zone associated with the client timestamp").
public struct PresenceEvent: Codable, Sendable, Equatable {
    public let id: String
    public let type: PresenceEventType
    public let timestamp: Date
    public let zone: String

    /// Creates an event; `id` is a client-supplied UUID so retries of the
    /// same batch dedupe on the server instead of double-counting.
    public init(id: String = UUID().uuidString.uppercased(),
                type: PresenceEventType,
                timestamp: Date,
                zone: String = TimeZone.current.identifier) {
        self.id = id
        self.type = type
        self.timestamp = timestamp
        self.zone = zone
    }

    private enum CodingKeys: String, CodingKey {
        case id, type, timestamp, zone
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        type = try container.decode(PresenceEventType.self, forKey: .type)
        timestamp = try HeedISO8601.decodeUTC(container, key: .timestamp)
        zone = try container.decode(String.self, forKey: .zone)
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(id, forKey: .id)
        try container.encode(type, forKey: .type)
        try HeedISO8601.encodeUTC(timestamp, to: &container, key: .timestamp)
        try container.encode(zone, forKey: .zone)
    }
}

/// UTC ISO-8601 encoding shared by every wire timestamp in the contract:
/// always serialized in UTC with an explicit `Z` suffix, never local time.
enum HeedISO8601 {
    /// A formatter pinned to UTC. Built per call: events are rare, and
    /// `ISO8601DateFormatter` is not `Sendable` so it cannot be shared.
    private static func makeFormatter() -> ISO8601DateFormatter {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        return formatter
    }

    /// Formats a date as an ISO-8601 UTC string ending in `Z`.
    static func string(from date: Date) -> String {
        makeFormatter().string(from: date)
    }

    /// Parses an ISO-8601 UTC string such as those the service echoes back.
    static func date(from string: String) -> Date? {
        makeFormatter().date(from: string)
    }

    /// Encodes a date under `key` as an ISO-8601 UTC string.
    static func encodeUTC<Key: CodingKey>(
        _ date: Date,
        to container: inout KeyedEncodingContainer<Key>,
        key: Key
    ) throws {
        try container.encode(string(from: date), forKey: key)
    }

    /// Decodes a date from an ISO-8601 UTC string stored under `key`.
    static func decodeUTC<Key: CodingKey>(
        _ container: KeyedDecodingContainer<Key>,
        key: Key
    ) throws -> Date {
        let raw = try container.decode(String.self, forKey: key)
        guard let date = date(from: raw) else {
            throw DecodingError.dataCorruptedError(
                forKey: key, in: container,
                debugDescription: "not an ISO-8601 UTC timestamp: \(raw)")
        }
        return date
    }
}
