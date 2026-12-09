import Foundation
import XCTest
@testable import HeedAgent

final class WorkingHoursTests: XCTestCase {
    private let config = AgentConfig.defaults // Mon–Fri 08:00–17:00 America/Chicago

    /// 2026-12-09 is a Wednesday; Chicago is UTC-6 in December.
    private func chicago(_ day: Int, _ hour: Int, _ minute: Int) -> Date {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "America/Chicago") ?? .current
        return calendar.date(from: DateComponents(
            year: 2026, month: 12, day: day, hour: hour, minute: minute)) ?? .distantPast
    }

    func testInsideAndBoundaries() {
        XCTAssertTrue(WorkingHours.contains(chicago(9, 8, 0), in: config))
        XCTAssertTrue(WorkingHours.contains(chicago(9, 16, 59), in: config))
        XCTAssertFalse(WorkingHours.contains(chicago(9, 7, 59), in: config))
        XCTAssertFalse(WorkingHours.contains(chicago(9, 17, 0), in: config))
    }

    func testWeekendIsOutside() {
        XCTAssertFalse(WorkingHours.contains(chicago(12, 10, 0), in: config)) // Saturday
        XCTAssertFalse(WorkingHours.contains(chicago(13, 10, 0), in: config)) // Sunday
        XCTAssertTrue(WorkingHours.contains(chicago(11, 10, 0), in: config)) // Friday
    }

    func testEvaluatedInTheConfiguredZoneNotTheMacZone() {
        // 15:00Z is 09:00 Tuesday in Chicago but 00:00 Wednesday in Tokyo.
        let instant = Date(timeIntervalSince1970: 1_765_292_400) // 2025-12-09T15:00:00Z
        XCTAssertTrue(WorkingHours.contains(instant, in: config))
        let tokyo = AgentConfig(
            promptCadenceSeconds: 2700, idleThresholdSeconds: 900, awayThresholdSeconds: 1800,
            inputLullSeconds: 5, offlineQueueRetentionSeconds: 1_209_600, maxClockSkewSeconds: 300,
            workingHours: config.workingHours, timeZone: "Asia/Tokyo")
        XCTAssertFalse(WorkingHours.contains(instant, in: tokyo))
    }

    func testUnparsableWindowNeverMatches() {
        let broken = AgentConfig(
            promptCadenceSeconds: 2700, idleThresholdSeconds: 900, awayThresholdSeconds: 1800,
            inputLullSeconds: 5, offlineQueueRetentionSeconds: 1_209_600, maxClockSkewSeconds: 300,
            workingHours: [WorkingHoursWindow(days: ["WEDNESDAY"], start: "soon", end: "17:00")],
            timeZone: "America/Chicago")
        XCTAssertFalse(WorkingHours.contains(chicago(9, 10, 0), in: broken))
    }
}

final class SyncStatusTests: XCTestCase {
    func testOnlineHasNoWarning() {
        XCTAssertNil(SyncStatus(state: .online, queuedCount: 0).warning)
        XCTAssertNil(SyncStatus.initial.warning)
    }

    func testEveryFailingStateWarnsAndMentionsTheQueue() {
        let states: [SyncState] = [.unreachable(reason: "x"), .unauthorized, .apiKeyUnavailable]
        for state in states {
            let warning = SyncStatus(state: state, queuedCount: 3).warning
            XCTAssertNotNil(warning, "\(state)")
            XCTAssertTrue(warning?.contains("3 items queued") ?? false, "\(state)")
        }
        XCTAssertTrue(SyncStatus(state: .unreachable(reason: "x"), queuedCount: 1).warning?
            .contains("1 item queued") ?? false)
    }

    func testWarningOutranksPendingPromptInMenuBarSymbol() {
        XCTAssertEqual(MenuBarAppearance.symbolName(hasPending: true, warning: "w"),
                       "exclamationmark.triangle.fill")
        XCTAssertEqual(MenuBarAppearance.symbolName(hasPending: false, warning: "w"),
                       "exclamationmark.triangle.fill")
        XCTAssertEqual(MenuBarAppearance.symbolName(hasPending: true, warning: nil), "bell.badge.fill")
        XCTAssertEqual(MenuBarAppearance.symbolName(hasPending: false, warning: nil), "bell")
    }

    @MainActor
    func testModelPublishesLatestStatus() {
        let model = SyncStatusModel()
        model.update(SyncStatus(state: .unauthorized, queuedCount: 2))
        XCTAssertEqual(model.status.state, .unauthorized)
        XCTAssertEqual(model.status.queuedCount, 2)
    }
}
