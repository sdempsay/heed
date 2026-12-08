import Foundation
import XCTest
@testable import HeedAgent

/// Canned HTTP response for sender tests; records what was sent.
final class StubURLProtocol: URLProtocol {
    struct CannedResponse {
        var statusCode: Int
        var body: Data
    }

    nonisolated(unsafe) static var canned: CannedResponse?
    nonisolated(unsafe) static var lastRequest: URLRequest?
    nonisolated(unsafe) static var lastBody: Data?

    override class func canInit(with request: URLRequest) -> Bool { true }

    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        Self.lastRequest = request
        if let body = request.httpBody {
            Self.lastBody = body
        } else if let stream = request.httpBodyStream {
            var data = Data()
            stream.open()
            let bufferSize = 4096
            let buffer = UnsafeMutablePointer<UInt8>.allocate(capacity: bufferSize)
            defer {
                buffer.deallocate()
                stream.close()
            }
            while stream.hasBytesAvailable {
                let read = stream.read(buffer, maxLength: bufferSize)
                data.append(buffer, count: read)
            }
            Self.lastBody = data
        }
        guard let canned = Self.canned else {
            client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
            return
        }
        let response = HTTPURLResponse(
            url: request.url ?? URL(string: "http://localhost")!,
            statusCode: canned.statusCode,
            httpVersion: "HTTP/1.1",
            headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: canned.body)
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}

    static func reset() {
        canned = nil
        lastRequest = nil
        lastBody = nil
    }
}

final class HttpEventSenderTests: XCTestCase {
    private var session: URLSession!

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

    private func makeSender(key: String? = "test-key") -> HttpEventSender {
        HttpEventSender(
            baseURL: URL(string: "http://heed.test")!,
            apiKeyProvider: StubApiKeyProvider(key: key),
            session: session)
    }

    private let sampleDate = Date(timeIntervalSince1970: 1_765_200_000)

    func testSendsBatchWithApiKeyHeaderAndJsonArrayBody() async throws {
        StubURLProtocol.canned = .init(statusCode: 200, body: Data())
        let sender = makeSender()
        let result = try await sender.send(events: [
            PresenceEvent(id: "E1", type: .active, timestamp: sampleDate, zone: "Z"),
            PresenceEvent(id: "E2", type: .idle, timestamp: sampleDate, zone: "Z"),
        ])
        XCTAssertNil(result) // empty 200 body means no per-item result

        let request = try XCTUnwrap(StubURLProtocol.lastRequest)
        XCTAssertEqual(request.url?.absoluteString, "http://heed.test/events")
        XCTAssertEqual(request.httpMethod, "POST")
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-Heed-Api-Key"), "test-key")
        let body = try XCTUnwrap(StubURLProtocol.lastBody)
        let decoded = try JSONDecoder().decode([PresenceEvent].self, from: body)
        XCTAssertEqual(decoded.map(\.id), ["E1", "E2"])
        XCTAssertEqual(decoded.map(\.type), [.active, .idle])
    }

    func testDecodesResultBody() async throws {
        let body = """
        {"accepted":["E1"],"duplicates":[],"rejected":[{"index":1,"reason":"bad type"}]}
        """
        StubURLProtocol.canned = .init(statusCode: 200, body: Data(body.utf8))
        let sender = makeSender()
        let result = try await sender.send(events: [
            PresenceEvent(id: "E1", type: .active, timestamp: sampleDate, zone: "Z"),
        ])
        let unwrapped = try XCTUnwrap(result)
        XCTAssertEqual(unwrapped.accepted, ["E1"])
        XCTAssertEqual(unwrapped.rejected.first?.reason, "bad type")
    }

    func testUnauthorizedThrows() async {
        StubURLProtocol.canned = .init(statusCode: 401, body: Data())
        let sender = makeSender()
        do {
            _ = try await sender.send(events: [
                PresenceEvent(id: "E1", type: .active, timestamp: sampleDate, zone: "Z"),
            ])
            XCTFail("expected unauthorized")
        } catch let error as EventDeliveryError {
            guard case .unauthorized = error else {
                return XCTFail("expected .unauthorized, got \(error)")
            }
        } catch {
            XCTFail("unexpected error: \(error)")
        }
    }

    func testBadRequestIsPermanent() async {
        StubURLProtocol.canned = .init(statusCode: 400, body: Data("nope".utf8))
        let sender = makeSender()
        do {
            _ = try await sender.send(events: [
                PresenceEvent(id: "E1", type: .active, timestamp: sampleDate, zone: "Z"),
            ])
            XCTFail("expected permanent rejection")
        } catch let error as EventDeliveryError {
            guard case let .permanent(status, body) = error else {
                return XCTFail("expected .permanent, got \(error)")
            }
            XCTAssertEqual(status, 400)
            XCTAssertEqual(body, "nope")
        } catch {
            XCTFail("unexpected error: \(error)")
        }
    }

    func testServerErrorIsTransient() async {
        StubURLProtocol.canned = .init(statusCode: 503, body: Data())
        let sender = makeSender()
        do {
            _ = try await sender.send(events: [
                PresenceEvent(id: "E1", type: .active, timestamp: sampleDate, zone: "Z"),
            ])
            XCTFail("expected transient failure")
        } catch let error as EventDeliveryError {
            guard case .transient = error else {
                return XCTFail("expected .transient, got \(error)")
            }
        } catch {
            XCTFail("unexpected error: \(error)")
        }
    }

    func testMissingApiKeyPropagates() async {
        StubURLProtocol.canned = .init(statusCode: 200, body: Data())
        let sender = makeSender(key: nil)
        do {
            _ = try await sender.send(events: [
                PresenceEvent(id: "E1", type: .active, timestamp: sampleDate, zone: "Z"),
            ])
            XCTFail("expected api key error")
        } catch is ApiKeyError {
            // Expected: the key could not be read.
        } catch {
            XCTFail("unexpected error: \(error)")
        }
    }
}

final class FileApiKeyProviderTests: XCTestCase {
    private var directory: URL!

    override func setUp() {
        directory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try? FileManager.default.createDirectory(
            at: directory, withIntermediateDirectories: true)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: directory)
    }

    private func writeConfig(_ json: String) throws -> String {
        let file = directory.appendingPathComponent("config.json")
        try json.write(to: file, atomically: true, encoding: .utf8)
        return file.path
    }

    func testReadsApiKeyFromFile() throws {
        let path = try writeConfig("{\"apiKey\":\"abc123\"}")
        let key = try FileApiKeyProvider(configPath: path).apiKey()
        XCTAssertEqual(key, "abc123")
    }

    func testMissingFileThrowsConfigMissing() {
        let path = directory.appendingPathComponent("absent.json").path
        XCTAssertThrowsError(try FileApiKeyProvider(configPath: path).apiKey()) { error in
            guard case ApiKeyError.configMissing = error else {
                return XCTFail("expected configMissing, got \(error)")
            }
        }
    }

    func testEmptyKeyThrowsKeyMissing() throws {
        let path = try writeConfig("{\"apiKey\":\"\"}")
        XCTAssertThrowsError(try FileApiKeyProvider(configPath: path).apiKey()) { error in
            guard case ApiKeyError.keyMissing = error else {
                return XCTFail("expected keyMissing, got \(error)")
            }
        }
    }

    func testMalformedJsonThrowsConfigUnreadable() throws {
        let path = try writeConfig("{not json")
        XCTAssertThrowsError(try FileApiKeyProvider(configPath: path).apiKey()) { error in
            guard case ApiKeyError.configUnreadable = error else {
                return XCTFail("expected configUnreadable, got \(error)")
            }
        }
    }
}
