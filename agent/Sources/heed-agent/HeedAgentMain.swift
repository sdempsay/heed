import AppKit
import Foundation
import HeedAgent

/// Wires the real sensing sources, state poller, and prompt UI together and
/// runs the app loop. All decisions live in `HeedAgent`; this file only
/// composes them.
@MainActor
@main
struct HeedAgentMain {
    static func main() {
        guard let baseURL = URL(string: HeedDefaults.serviceBaseURLString) else {
            fail("invalid service base URL", code: 1)
        }
        let apiKeyProvider = FileApiKeyProvider()
        do {
            _ = try apiKeyProvider.apiKey()
        } catch {
            fail("cannot read API key (\(error)): check ~/.config/heed/config.json", code: 1)
        }

        // Cached backend configuration (if any) seeds the presence idle
        // threshold; the state poller applies later changes to prompt gating.
        let configStore = FileConfigStore()
        var idleThreshold = HeedDefaults.idleThresholdSeconds
        do {
            if let cached = try configStore.load() {
                idleThreshold = cached.config.idleThresholdSeconds
            }
        } catch {
            note("config cache unreadable, using defaults: \(error)")
        }

        let idleProvider = SystemIdleTimeProvider()
        let sender = HttpEventSender(baseURL: baseURL, apiKeyProvider: apiKeyProvider)
        let monitor = PresenceMonitor(
            idleProvider: idleProvider,
            idleThresholdSeconds: idleThreshold,
            sender: sender)
        let observer = SystemPresenceObserver(monitor: monitor)
        observer.start()

        let prompter = UserNotificationPrompter()
        let center = PromptCenter(
            notifier: prompter,
            answerer: HttpPromptAnswerer(baseURL: baseURL, apiKeyProvider: apiKeyProvider))
        let menuBar = MenuBarPromptController(center: center)
        let poller = StatePoller(
            fetcher: HttpStateFetcher(baseURL: baseURL, apiKeyProvider: apiKeyProvider),
            configStore: configStore,
            presence: monitor,
            idle: idleProvider,
            sink: center)
        prompter.onAnswer = { answer, promptID in
            _ = await center.answer(answer, promptID: promptID)
        }
        prompter.onOpen = { menuBar.showPopover() }
        // The service needs a fresh look after every answer, so the same
        // prompt is not offered twice.
        center.onAnswered = { _ = await poller.poll() }

        let app = NSApplication.shared
        app.setActivationPolicy(.accessory)

        Task { await prompter.start() }
        Task { await runPresence(monitor) }
        Task {
            await poller.run()
            if await poller.isHalted {
                // 401: the contract says stop syncing and warn.
                fail("API key rejected; state polling halted", code: 2)
            }
        }
        withExtendedLifetime((observer, menuBar)) {
            app.run()
        }
    }

    private static func runPresence(_ monitor: PresenceMonitor) async {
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
                fail("API key rejected; presence sync halted", code: 2)
            }
        }
    }

    private static func note(_ message: String) {
        FileHandle.standardError.write(Data("heed-agent: \(message)\n".utf8))
    }

    private static func fail(_ message: String, code: Int32) -> Never {
        note(message)
        exit(code)
    }
}
