import Foundation

/// Supplies the shared API key sent as `X-Heed-Api-Key` on every request.
public protocol ApiKeyProviding: Sendable {
    /// Returns the current API key, or throws `ApiKeyError`.
    func apiKey() throws -> String
}

/// Why the API key could not be read.
public enum ApiKeyError: Error {
    /// The config file does not exist at the expected path.
    case configMissing(path: String)

    /// The config file exists but could not be read or parsed.
    case configUnreadable(path: String, underlying: any Error)

    /// The config file parsed but carries no API key.
    case keyMissing(path: String)
}

/// Reads the API key from `~/.config/heed/config.json`
/// (`{"apiKey": "..."}`). Keychain storage is a later item; the file
/// location and shape match the agent's documented config.
public struct FileApiKeyProvider: ApiKeyProviding {
    private let configPath: String

    /// Creates a provider for the default config location, or a custom one
    /// for tests.
    public init(configPath: String = NSHomeDirectory() + "/.config/heed/config.json") {
        self.configPath = configPath
    }

    public func apiKey() throws -> String {
        guard FileManager.default.fileExists(atPath: configPath) else {
            throw ApiKeyError.configMissing(path: configPath)
        }
        let data: Data
        do {
            data = try Data(contentsOf: URL(fileURLWithPath: configPath))
        } catch {
            throw ApiKeyError.configUnreadable(path: configPath, underlying: error)
        }
        struct ConfigFile: Codable {
            let apiKey: String
        }
        let config: ConfigFile
        do {
            config = try JSONDecoder().decode(ConfigFile.self, from: data)
        } catch {
            throw ApiKeyError.configUnreadable(path: configPath, underlying: error)
        }
        guard !config.apiKey.isEmpty else {
            throw ApiKeyError.keyMissing(path: configPath)
        }
        return config.apiKey
    }
}
