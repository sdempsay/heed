import Foundation

/// The prompt policy values of `GET /state`. Unknown wire values decode as
/// `quiet`, per HTTP-CONTRACT.md.
public enum PromptPolicy: String, Sendable, Equatable {
    case quiet
    case ask
    case awayRecovery = "away-recovery"
}

extension PromptPolicy: Decodable {
    public init(from decoder: Decoder) throws {
        let raw = try decoder.singleValueContainer().decode(String.self)
        self = PromptPolicy(rawValue: raw) ?? .quiet
    }
}

/// The away window an away-recovery prompt covers.
public struct AwayWindow: Sendable, Equatable, Decodable {
    public let start: Date
    public let end: Date

    public init(start: Date, end: Date) {
        self.start = start
        self.end = end
    }

    private enum CodingKeys: String, CodingKey {
        case start, end
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        start = try HeedISO8601.decodeLenientUTC(container, key: .start)
        end = try HeedISO8601.decodeLenientUTC(container, key: .end)
    }
}

/// The parts of the `GET /state` response the agent acts on. Fields the
/// agent does not use yet (sub-tasks, `nextPromptAt`, `suppressedUntil`)
/// are ignored on decode.
public struct StateResponse: Sendable, Equatable, Decodable {
    public let policy: PromptPolicy
    public let prompt: String?
    public let latestCheckIn: String?
    public let configVersion: String?
    public let config: AgentConfig?
    public let awayWindow: AwayWindow?

    public init(policy: PromptPolicy,
                prompt: String? = nil,
                latestCheckIn: String? = nil,
                configVersion: String? = nil,
                config: AgentConfig? = nil,
                awayWindow: AwayWindow? = nil) {
        self.policy = policy
        self.prompt = prompt
        self.latestCheckIn = latestCheckIn
        self.configVersion = configVersion
        self.config = config
        self.awayWindow = awayWindow
    }
}

extension HeedISO8601 {
    /// Parses a UTC timestamp with or without fractional seconds; the Java
    /// service serializes `Instant`s, which carry fractions when non-zero.
    static func lenientDate(from string: String) -> Date? {
        if let date = date(from: string) { return date }
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        return formatter.date(from: string)
    }

    /// Decodes a lenient UTC timestamp stored under `key`.
    static func decodeLenientUTC<Key: CodingKey>(
        _ container: KeyedDecodingContainer<Key>,
        key: Key
    ) throws -> Date {
        let raw = try container.decode(String.self, forKey: key)
        guard let date = lenientDate(from: raw) else {
            throw DecodingError.dataCorruptedError(
                forKey: key, in: container,
                debugDescription: "not an ISO-8601 UTC timestamp: \(raw)")
        }
        return date
    }
}
