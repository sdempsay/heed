import Foundation
import HeedAgent

/// Wires the real sensing sources into the monitor and runs the tick loop.
/// All decisions live in `HeedAgent`; this file only composes them.
@MainActor
@main
struct HeedAgentMain {
    static func main() async {
        guard let baseURL = URL(string: HeedDefaults.serviceBaseURLString) else {
            FileHandle.standardError.write(Data("heed-agent: invalid service base URL\n".utf8))
            exit(1)
        }
        let apiKeyProvider = FileApiKeyProvider()
        do {
            _ = try apiKeyProvider.apiKey()
        } catch {
            FileHandle.standardError.write(
                Data("heed-agent: cannot read API key (\(error)): check ~/.config/heed/config.json\n".utf8))
            exit(1)
        }

        let sender = HttpEventSender(baseURL: baseURL, apiKeyProvider: apiKeyProvider)
        let monitor = PresenceMonitor(
            idleProvider: SystemIdleTimeProvider(),
            sender: sender)
        let observer = SystemPresenceObserver(monitor: monitor)
        observer.start()
        await monitor.start()

        while !Task.isCancelled {
            do {
                try await Task.sleep(
                    nanoseconds: UInt64(HeedDefaults.tickIntervalSeconds * 1_000_000_000))
            } catch {
                // Task cancelled at shutdown; leave the loop.
                break
            }
            await monitor.tick()
            if await monitor.isHalted {
                // 401: the contract says stop syncing and warn.
                FileHandle.standardError.write(
                    Data("heed-agent: API key rejected; presence sync halted\n".utf8))
                exit(2)
            }
        }
    }
}
