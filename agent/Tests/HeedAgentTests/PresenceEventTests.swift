import Foundation
import XCTest
@testable import HeedAgent

final class PresenceEventTests: XCTestCase {
    func testEncodesWireShapeWithUtcTimestamp() throws {
        // 1_796_743_800 == 2026-12-08T15:30:00Z, the contract's example.
        let date = Date(timeIntervalSince1970: 1_796_743_800)
        let event = PresenceEvent(id: "ABC-123", type: .active, timestamp: date, zone: "America/Chicago")
        let data = try JSONEncoder().encode(event)
        let json = try JSONSerialization.jsonObject(with: data) as! [String: String]
        XCTAssertEqual(json["id"], "ABC-123")
        XCTAssertEqual(json["type"], "active")
        XCTAssertEqual(json["timestamp"], "2026-12-08T15:30:00Z")
        XCTAssertEqual(json["zone"], "America/Chicago")
    }

    func testDecodesWireShape() throws {
        let json = """
        {"id":"E1","type":"locked","timestamp":"2026-12-08T15:30:00Z","zone":"Z"}
        """
        let event = try JSONDecoder().decode(
            PresenceEvent.self, from: Data(json.utf8))
        XCTAssertEqual(event.id, "E1")
        XCTAssertEqual(event.type, .locked)
        XCTAssertEqual(HeedISO8601.string(from: event.timestamp), "2026-12-08T15:30:00Z")
        XCTAssertEqual(event.zone, "Z")
    }

    func testDecodeRejectsNonUtcTimestamp() {
        let json = """
        {"id":"E1","type":"idle","timestamp":"not-a-date","zone":"Z"}
        """
        XCTAssertThrowsError(try JSONDecoder().decode(
            PresenceEvent.self, from: Data(json.utf8)))
    }

    func testEventTypeRawValuesMatchContract() {
        XCTAssertEqual(PresenceEventType.allCases.map(\.rawValue),
                       ["active", "idle", "locked", "woke"])
    }

    func testEventsResultDecodesContractExample() throws {
        let json = """
        {
          "accepted": ["event-uuid-1"],
          "duplicates": ["event-uuid-2"],
          "rejected": [
            {"index":2,"id":"event-uuid-3","reason":"timestamp is too far in the future"}
          ]
        }
        """
        let result = try JSONDecoder().decode(EventsResult.self, from: Data(json.utf8))
        XCTAssertEqual(result.accepted, ["event-uuid-1"])
        XCTAssertEqual(result.duplicates, ["event-uuid-2"])
        XCTAssertEqual(result.rejected.count, 1)
        XCTAssertEqual(result.rejected.first?.index, 2)
        XCTAssertEqual(result.rejected.first?.id, "event-uuid-3")
        XCTAssertEqual(result.rejected.first?.reason, "timestamp is too far in the future")
    }

    func testEventsResultRejectedIdIsOptional() throws {
        let json = """
        {"accepted":[],"duplicates":[],"rejected":[{"index":0,"reason":"bad type"}]}
        """
        let result = try JSONDecoder().decode(EventsResult.self, from: Data(json.utf8))
        XCTAssertNil(result.rejected.first?.id)
    }
}
