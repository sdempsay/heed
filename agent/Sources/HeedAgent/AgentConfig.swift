import Foundation

/// One working-hours window from the backend configuration.
public struct WorkingHoursWindow: Codable, Sendable, Equatable {
    public let days: [String]
    public let start: String
    public let end: String

    public init(days: [String], start: String, end: String) {
        self.days = days
        self.start = start
        self.end = end
    }
}

/// Backend-authoritative configuration from `GET /state`, with the built-in
/// defaults from HTTP-CONTRACT.md for any field the service omits.
public struct AgentConfig: Codable, Sendable, Equatable {
    public let promptCadenceSeconds: Double
    public let idleThresholdSeconds: Double
    public let awayThresholdSeconds: Double
    public let inputLullSeconds: Double
    public let offlineQueueRetentionSeconds: Double
    public let maxClockSkewSeconds: Double
    public let workingHours: [WorkingHoursWindow]
    public let timeZone: String

    /// The built-in defaults used until a backend configuration is applied.
    public static let defaults = AgentConfig(
        promptCadenceSeconds: 2700,
        idleThresholdSeconds: HeedDefaults.idleThresholdSeconds,
        awayThresholdSeconds: 1800,
        inputLullSeconds: 5,
        offlineQueueRetentionSeconds: 1_209_600,
        maxClockSkewSeconds: 300,
        workingHours: [WorkingHoursWindow(
            days: ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY"],
            start: "08:00", end: "17:00")],
        timeZone: "America/Chicago")

    public init(promptCadenceSeconds: Double,
                idleThresholdSeconds: Double,
                awayThresholdSeconds: Double,
                inputLullSeconds: Double,
                offlineQueueRetentionSeconds: Double,
                maxClockSkewSeconds: Double,
                workingHours: [WorkingHoursWindow],
                timeZone: String) {
        self.promptCadenceSeconds = promptCadenceSeconds
        self.idleThresholdSeconds = idleThresholdSeconds
        self.awayThresholdSeconds = awayThresholdSeconds
        self.inputLullSeconds = inputLullSeconds
        self.offlineQueueRetentionSeconds = offlineQueueRetentionSeconds
        self.maxClockSkewSeconds = maxClockSkewSeconds
        self.workingHours = workingHours
        self.timeZone = timeZone
    }

    private enum CodingKeys: String, CodingKey {
        case promptCadenceSeconds, idleThresholdSeconds, awayThresholdSeconds
        case inputLullSeconds, offlineQueueRetentionSeconds, maxClockSkewSeconds
        case workingHours, timeZone
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let fallback = AgentConfig.defaults
        promptCadenceSeconds = try container.decodeIfPresent(
            Double.self, forKey: .promptCadenceSeconds) ?? fallback.promptCadenceSeconds
        idleThresholdSeconds = try container.decodeIfPresent(
            Double.self, forKey: .idleThresholdSeconds) ?? fallback.idleThresholdSeconds
        awayThresholdSeconds = try container.decodeIfPresent(
            Double.self, forKey: .awayThresholdSeconds) ?? fallback.awayThresholdSeconds
        inputLullSeconds = try container.decodeIfPresent(
            Double.self, forKey: .inputLullSeconds) ?? fallback.inputLullSeconds
        offlineQueueRetentionSeconds = try container.decodeIfPresent(
            Double.self, forKey: .offlineQueueRetentionSeconds) ?? fallback.offlineQueueRetentionSeconds
        maxClockSkewSeconds = try container.decodeIfPresent(
            Double.self, forKey: .maxClockSkewSeconds) ?? fallback.maxClockSkewSeconds
        workingHours = try container.decodeIfPresent(
            [WorkingHoursWindow].self, forKey: .workingHours) ?? fallback.workingHours
        timeZone = try container.decodeIfPresent(
            String.self, forKey: .timeZone) ?? fallback.timeZone
    }
}

/// A configuration together with the backend version that produced it.
public struct CachedConfig: Codable, Sendable, Equatable {
    public let configVersion: String
    public let config: AgentConfig

    public init(configVersion: String, config: AgentConfig) {
        self.configVersion = configVersion
        self.config = config
    }
}

/// Why the configuration cache could not be read or written.
public enum ConfigStoreError: Error {
    /// The cache file exists but could not be read or parsed.
    case unreadable(path: String, underlying: any Error)

    /// The cache file could not be written.
    case unwritable(path: String, underlying: any Error)
}

/// Persists the last successfully applied backend configuration.
public protocol ConfigStoring: Sendable {
    /// Returns the cached configuration, or nil when none was saved yet.
    /// Throws `ConfigStoreError.unreadable` for a damaged cache.
    func load() throws -> CachedConfig?

    /// Replaces the cached configuration. Throws `ConfigStoreError.unwritable`.
    func save(_ cached: CachedConfig) throws
}

/// Stores the cache at `~/Library/Application Support/Heed/config-cache.json`
/// with user-only permissions.
public struct FileConfigStore: ConfigStoring {
    private let path: String

    /// Creates a store for the default location, or a custom one for tests.
    public init(path: String = NSHomeDirectory() + "/Library/Application Support/Heed/config-cache.json") {
        self.path = path
    }

    public func load() throws -> CachedConfig? {
        guard FileManager.default.fileExists(atPath: path) else { return nil }
        do {
            let data = try Data(contentsOf: URL(fileURLWithPath: path))
            return try JSONDecoder().decode(CachedConfig.self, from: data)
        } catch {
            throw ConfigStoreError.unreadable(path: path, underlying: error)
        }
    }

    public func save(_ cached: CachedConfig) throws {
        let url = URL(fileURLWithPath: path)
        do {
            try FileManager.default.createDirectory(
                at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            let data = try JSONEncoder().encode(cached)
            try data.write(to: url, options: .atomic)
            try FileManager.default.setAttributes(
                [.posixPermissions: 0o600], ofItemAtPath: path)
        } catch {
            throw ConfigStoreError.unwritable(path: path, underlying: error)
        }
    }
}
