import Foundation
import XCTest
@testable import HeedAgent

final class HttpStateAndAnswerTests: XCTestCase {
    private var session: URLSession!
    private let baseURL = URL(string: "http://heed.test")!

    override func setUp() {
        StubURLProtocol.reset()
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubURLProtocol.self]
        session = URLSession(configuration: configuration)
    }

    override func tearDown() {
        session.invalidateAndCancel()
        StubURLProtocol.reset()
    }

    private func fetcher(key: String? = "test-key") -> HttpStateFetcher {
        HttpStateFetcher(baseURL: baseURL, apiKeyProvider: StubApiKeyProvider(key: key), session: session)
    }

    private func answerer() -> HttpPromptAnswerer {
        HttpPromptAnswerer(baseURL: baseURL, apiKeyProvider: StubApiKeyProvider(key: "test-key"), session: session)
    }

    private let prompt = PendingPrompt(
        id: "PROMPT-1", text: "?", policy: .ask, receivedAt: Date(timeIntervalSince1970: 0))
    private let at = Date(timeIntervalSince1970: 1_765_200_000) // 2025-12-08T13:20:00Z

    func testFetchSendsGetWithKeyAndKnownConfigVersion() async throws {
        StubURLProtocol.canned = .init(statusCode: 200, body: Data(#"{"policy":"ask","prompt":"Hi?"}"#.utf8))
        let state = try await fetcher().fetchState(knownConfigVersion: "sha256:v1")
        XCTAssertEqual(state.policy, .ask)
        XCTAssertEqual(state.prompt, "Hi?")
        let request = try XCTUnwrap(StubURLProtocol.lastRequest)
        XCTAssertEqual(request.url?.absoluteString, "http://heed.test/state")
        XCTAssertEqual(request.httpMethod, "GET")
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-Heed-Api-Key"), "test-key")
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-Heed-Config-Version"), "sha256:v1")
    }

    func testFetchOmitsVersionHeaderWhenUnknown() async throws {
        StubURLProtocol.canned = .init(statusCode: 200, body: Data(#"{"policy":"quiet"}"#.utf8))
        _ = try await fetcher().fetchState(knownConfigVersion: nil)
        let request = try XCTUnwrap(StubURLProtocol.lastRequest)
        XCTAssertNil(request.value(forHTTPHeaderField: "X-Heed-Config-Version"))
    }

    func testFetchClassifiesFailures() async {
        for (status, body) in [(401, ""), (500, ""), (200, "not json")] {
            StubURLProtocol.canned = .init(statusCode: status, body: Data(body.utf8))
            do {
                _ = try await fetcher().fetchState(knownConfigVersion: nil)
                XCTFail("expected failure for \(status)")
            } catch EventDeliveryError.unauthorized {
                XCTAssertEqual(status, 401)
            } catch EventDeliveryError.transient {
                XCTAssertNotEqual(status, 401)
            } catch {
                XCTFail("unexpected error \(error)")
            }
        }
    }

    func testCheckInPostsEntryWithPromptIdAndUtcTimestamp() async throws {
        StubURLProtocol.canned = .init(statusCode: 200, body: Data())
        try await answerer().send(.checkIn(notes: "Fixed HAProxy"), for: prompt, at: at)
        let request = try XCTUnwrap(StubURLProtocol.lastRequest)
        XCTAssertEqual(request.url?.absoluteString, "http://heed.test/entries")
        XCTAssertEqual(request.httpMethod, "POST")
        let body = try XCTUnwrap(StubURLProtocol.lastBody)
        let json = try XCTUnwrap(try JSONSerialization.jsonObject(with: body) as? [String: Any])
        XCTAssertEqual(json["id"] as? String, "PROMPT-1")
        XCTAssertEqual(json["notes"] as? String, "Fixed HAProxy")
        XCTAssertEqual(json["timestamp"] as? String, "2025-12-08T13:20:00Z")
        XCTAssertEqual(json["zone"] as? String, TimeZone.current.identifier)
    }

    func testSnoozePostsReplyWithoutDuration() async throws {
        StubURLProtocol.canned = .init(statusCode: 200, body: Data())
        try await answerer().send(.snooze15, for: prompt, at: at)
        let request = try XCTUnwrap(StubURLProtocol.lastRequest)
        XCTAssertEqual(request.url?.absoluteString, "http://heed.test/replies")
        let body = try XCTUnwrap(StubURLProtocol.lastBody)
        let json = try XCTUnwrap(try JSONSerialization.jsonObject(with: body) as? [String: Any])
        XCTAssertEqual(json["kind"] as? String, "snooze-15")
        XCTAssertNil(json["durationMinutes"])
    }

    func testMeetingPostsReplyWithDuration() async throws {
        StubURLProtocol.canned = .init(statusCode: 200, body: Data())
        try await answerer().send(.inMeeting(durationMinutes: 45), for: prompt, at: at)
        let body = try XCTUnwrap(StubURLProtocol.lastBody)
        let json = try XCTUnwrap(try JSONSerialization.jsonObject(with: body) as? [String: Any])
        XCTAssertEqual(json["kind"] as? String, "in-a-meeting")
        XCTAssertEqual(json["durationMinutes"] as? Int, 45)
        XCTAssertEqual(json["id"] as? String, "PROMPT-1")
    }

    func testAnswerFailureIsTransientOn500() async {
        StubURLProtocol.canned = .init(statusCode: 500, body: Data())
        do {
            try await answerer().send(.snooze15, for: prompt, at: at)
            XCTFail("expected failure")
        } catch EventDeliveryError.transient {
            // expected
        } catch {
            XCTFail("unexpected error \(error)")
        }
    }
}

final class FileConfigStoreTests: XCTestCase {
    private var directory: URL!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("heed-config-\(UUID().uuidString)")
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    func testMissingFileLoadsNil() throws {
        let store = FileConfigStore(path: directory.appendingPathComponent("config-cache.json").path)
        XCTAssertNil(try store.load())
    }

    func testRoundTripWithUserOnlyPermissions() throws {
        let path = directory.appendingPathComponent("nested/config-cache.json").path
        let store = FileConfigStore(path: path)
        let cached = CachedConfig(configVersion: "sha256:v1", config: .defaults)
        try store.save(cached)
        XCTAssertEqual(try store.load(), cached)
        let attributes = try FileManager.default.attributesOfItem(atPath: path)
        XCTAssertEqual(attributes[.posixPermissions] as? Int, 0o600)
    }

    func testCorruptCacheThrowsUnreadable() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let path = directory.appendingPathComponent("config-cache.json").path
        try Data("{nope".utf8).write(to: URL(fileURLWithPath: path))
        XCTAssertThrowsError(try FileConfigStore(path: path).load()) { error in
            guard case ConfigStoreError.unreadable = error else {
                return XCTFail("expected unreadable, got \(error)")
            }
        }
    }
}
