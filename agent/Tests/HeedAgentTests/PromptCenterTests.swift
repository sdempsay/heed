import Foundation
import XCTest
@testable import HeedAgent

@MainActor
final class FakeNotifier: PromptNotifying {
    private(set) var posted: [String] = []
    private(set) var withdrawn: [String] = []

    func post(_ prompt: PendingPrompt) async { posted.append(prompt.id) }
    func withdraw(promptID: String) { withdrawn.append(promptID) }
}

final class FakeAnswerer: PromptAnswering, @unchecked Sendable {
    var error: (any Error)?
    private(set) var sent: [(PromptAnswer, String, Date)] = []

    func send(_ answer: PromptAnswer, for prompt: PendingPrompt, at date: Date) async throws {
        sent.append((answer, prompt.id, date))
        if let error { throw error }
    }
}

@MainActor
final class PromptCenterTests: XCTestCase {
    private let notifier = FakeNotifier()
    private let answerer = FakeAnswerer()
    private let at = Date(timeIntervalSince1970: 1_765_200_000)

    private func makeCenter() -> PromptCenter {
        PromptCenter(notifier: notifier, answerer: answerer, now: { [at] in at })
    }

    private func prompt(_ id: String) -> PendingPrompt {
        PendingPrompt(id: id, text: "What now?", policy: .ask, receivedAt: at)
    }

    func testReceiveHoldsOnePromptAndNotifiesOnce() async {
        let center = makeCenter()
        let first = await center.receive(prompt("A"))
        let second = await center.receive(prompt("B"))
        XCTAssertTrue(first)
        XCTAssertFalse(second)
        XCTAssertEqual(center.pending?.id, "A")
        XCTAssertEqual(notifier.posted, ["A"])
    }

    func testForceCheckInCreatesPromptWithoutPolicyGating() async {
        let center = makeCenter()

        let created = await center.forceCheckIn()

        XCTAssertTrue(created)
        XCTAssertEqual(center.pending?.policy, .ask)
        XCTAssertEqual(center.pending?.text, HeedDefaults.cannedPrompt)
        XCTAssertEqual(center.pending?.receivedAt, at)
        XCTAssertEqual(notifier.posted.count, 1)
    }

    func testForceCheckInDoesNotReplaceExistingPrompt() async {
        let center = makeCenter()
        _ = await center.receive(prompt("A"))

        let created = await center.forceCheckIn()

        XCTAssertFalse(created)
        XCTAssertEqual(center.pending?.id, "A")
        XCTAssertEqual(notifier.posted, ["A"])
    }

    func testPromptStaysPendingUntilAnswered() async {
        let center = makeCenter()
        _ = await center.receive(prompt("A"))
        // Time and repeated polls do not clear it.
        _ = await center.receive(prompt("B"))
        XCTAssertNotNil(center.pending)
        let outcome = await center.answer(.checkIn(notes: "Fixed HAProxy"))
        XCTAssertEqual(outcome, .answered)
        XCTAssertNil(center.pending)
        XCTAssertEqual(notifier.withdrawn, ["A"])
        XCTAssertEqual(answerer.sent.first?.1, "A")
        XCTAssertEqual(answerer.sent.first?.2, at)
    }

    func testAnsweringClearsPromptAndAllowsTheNextOne() async {
        let center = makeCenter()
        _ = await center.receive(prompt("A"))
        _ = await center.answer(.snooze15)
        let next = await center.receive(prompt("B"))
        XCTAssertTrue(next)
        XCTAssertEqual(center.pending?.id, "B")
    }

    func testFailedDeliveryKeepsPromptPendingAndRecordsError() async {
        let center = makeCenter()
        _ = await center.receive(prompt("A"))
        answerer.error = EventDeliveryError.transient(reason: "down")
        let outcome = await center.answer(.checkIn(notes: "work"))
        XCTAssertEqual(outcome, .rejected(.unreachable(reason: "down")))
        XCTAssertEqual(center.pending?.id, "A")
        XCTAssertEqual(center.lastError, .unreachable(reason: "down"))
        XCTAssertTrue(notifier.withdrawn.isEmpty)

        answerer.error = nil
        let retry = await center.answer(.checkIn(notes: "work"))
        XCTAssertEqual(retry, .answered)
        XCTAssertNil(center.lastError)
        // The retry reuses the prompt id, so the service can dedupe.
        XCTAssertEqual(answerer.sent.map(\.1), ["A", "A"])
    }

    func testErrorClassification() async {
        let center = makeCenter()
        _ = await center.receive(prompt("A"))
        answerer.error = EventDeliveryError.unauthorized
        let unauthorized = await center.answer(.snooze15)
        XCTAssertEqual(unauthorized, .rejected(.unauthorized))
        answerer.error = EventDeliveryError.permanent(statusCode: 400, body: "bad")
        let permanent = await center.answer(.snooze15)
        XCTAssertEqual(permanent, .rejected(.rejectedByService(statusCode: 400)))
        answerer.error = ApiKeyError.keyMissing(service: "p", account: "p")
        let key = await center.answer(.snooze15)
        XCTAssertEqual(key, .rejected(.apiKeyUnavailable))
    }

    func testInvalidAnswersAreRejectedWithoutSending() async {
        let center = makeCenter()
        _ = await center.receive(prompt("A"))
        let blank = await center.answer(.checkIn(notes: "  \n"))
        XCTAssertEqual(blank, .rejected(.emptyNotes))
        let odd = await center.answer(.inMeeting(durationMinutes: 20))
        XCTAssertEqual(odd, .rejected(.unsupportedMeetingDuration(20)))
        XCTAssertTrue(answerer.sent.isEmpty)
        XCTAssertNotNil(center.pending)
    }

    func testNoPendingOrStaleNotificationReplyIsIgnored() async {
        let center = makeCenter()
        let none = await center.answer(.snooze15)
        XCTAssertEqual(none, .noMatchingPrompt)
        _ = await center.receive(prompt("B"))
        let stale = await center.answer(.checkIn(notes: "late"), promptID: "A")
        XCTAssertEqual(stale, .noMatchingPrompt)
        XCTAssertTrue(answerer.sent.isEmpty)
        XCTAssertEqual(center.pending?.id, "B")
        let matching = await center.answer(.checkIn(notes: "now"), promptID: "B")
        XCTAssertEqual(matching, .answered)
    }

    func testAnsweredCallbackFiresAfterClear() async {
        let center = makeCenter()
        var pendingAtCallback: PendingPrompt?
        var called = 0
        center.onAnswered = { [unowned center] in
            called += 1
            pendingAtCallback = center.pending
        }
        _ = await center.receive(prompt("A"))
        _ = await center.answer(.inMeeting(durationMinutes: 45))
        XCTAssertEqual(called, 1)
        XCTAssertNil(pendingAtCallback)
    }
}
