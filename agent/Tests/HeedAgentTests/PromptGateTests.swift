import XCTest
@testable import HeedAgent

final class PromptGateTests: XCTestCase {
    private func evaluate(_ policy: PromptPolicy,
                          prompt: String? = "Phrased?",
                          presence: PresenceMonitor.State = .active,
                          idle: Double = 10,
                          threshold: Double = 900) -> PromptGateDecision {
        PromptGate.evaluate(
            state: StateResponse(policy: policy, prompt: prompt),
            presence: presence, idleSeconds: idle, idleThresholdSeconds: threshold)
    }

    func testAskWhileActivePrompts() {
        XCTAssertEqual(evaluate(.ask),
                       .prompt(policy: .ask, text: "Phrased?", awayWindow: nil))
    }

    func testAwayRecoveryWhileActivePromptsWithWindow() {
        let window = AwayWindow(start: Date(timeIntervalSince1970: 100),
                                end: Date(timeIntervalSince1970: 2_200))
        let decision = PromptGate.evaluate(
            state: StateResponse(policy: .awayRecovery, prompt: "Back?", awayWindow: window),
            presence: .active, idleSeconds: 1, idleThresholdSeconds: 900)
        XCTAssertEqual(decision, .prompt(policy: .awayRecovery, text: "Back?", awayWindow: window))
    }

    func testQuietNeverPrompts() {
        XCTAssertEqual(evaluate(.quiet), .suppress(.quiet))
    }

    func testIdleOrLockedMachineIsNotPrompted() {
        XCTAssertEqual(evaluate(.ask, presence: .idle), .suppress(.presenceNotActive(.idle)))
        XCTAssertEqual(evaluate(.awayRecovery, presence: .locked),
                       .suppress(.presenceNotActive(.locked)))
    }

    func testIdleBeyondThresholdSuppressesEvenIfMonitorStillActive() {
        XCTAssertEqual(evaluate(.ask, idle: 900, threshold: 900),
                       .suppress(.idleBeyondThreshold(idleSeconds: 900)))
        XCTAssertEqual(evaluate(.ask, idle: 899, threshold: 900),
                       .prompt(policy: .ask, text: "Phrased?", awayWindow: nil))
    }

    func testMissingPromptTextFallsBackToCannedText() {
        XCTAssertEqual(evaluate(.ask, prompt: nil),
                       .prompt(policy: .ask, text: HeedDefaults.cannedPrompt, awayWindow: nil))
        XCTAssertEqual(evaluate(.awayRecovery, prompt: ""),
                       .prompt(policy: .awayRecovery,
                               text: HeedDefaults.cannedRecoveryPrompt, awayWindow: nil))
    }

    func testUnknownPolicyDecodesAsQuiet() throws {
        let state = try JSONDecoder().decode(
            StateResponse.self, from: Data(#"{"policy":"shout","prompt":"x"}"#.utf8))
        XCTAssertEqual(state.policy, .quiet)
    }

    func testDecodesFullStateIncludingFractionalAwayWindow() throws {
        let json = """
        {"policy":"away-recovery","prompt":"Back?","configVersion":"sha256:abc",
         "config":{"idleThresholdSeconds":600},
         "awayWindow":{"start":"2026-12-08T14:00:00Z","end":"2026-12-08T14:35:00.250Z"},
         "subTasks":[{"id":"SP-1","title":"x"}],"nextPromptAt":"2026-12-08T15:00:00Z"}
        """
        let state = try JSONDecoder().decode(StateResponse.self, from: Data(json.utf8))
        XCTAssertEqual(state.policy, .awayRecovery)
        XCTAssertEqual(state.configVersion, "sha256:abc")
        XCTAssertEqual(state.config?.idleThresholdSeconds, 600)
        XCTAssertEqual(state.config?.promptCadenceSeconds, 2700) // omitted -> default
        let window = try XCTUnwrap(state.awayWindow)
        XCTAssertEqual(window.end.timeIntervalSince(window.start), 2100.25, accuracy: 0.001)
    }
}
