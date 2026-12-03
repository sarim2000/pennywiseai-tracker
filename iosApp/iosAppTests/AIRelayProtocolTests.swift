import Foundation
import XCTest
@testable import iosApp

final class AIRelayProtocolTests: XCTestCase {
    func testServerRequiresAnOriginAndBuildsAuthenticatedWebSocket() throws {
        XCTAssertNil(AIRelayServer(address: "http://fixture.example"))
        XCTAssertNil(AIRelayServer(address: "https://fixture.example/mcp"))
        XCTAssertNil(AIRelayServer(address: "https://fixture.example/?code=123"))
        XCTAssertNil(AIRelayServer(address: "https://tag@fixture.example"))
        let endpoint = try XCTUnwrap(AIRelayServer(address: "https://FIXTURE.example:8443/"))
        XCTAssertEqual(endpoint.connector.absoluteString, "https://fixture.example:8443/mcp")
        let credentials = AIRelayCredentials(deviceId: String(repeating: "a", count: 32),
                                             secret: String(repeating: "B", count: 43))
        XCTAssertTrue(credentials.isValid)
        XCTAssertFalse(AIRelayCredentials(deviceId: "unsafe", secret: "\r\n").isValid)
        let request = try endpoint.request(["device", "connect"], method: "GET", credentials: credentials, socket: true)
        XCTAssertEqual(request.url?.absoluteString, "wss://fixture.example:8443/device/connect")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Device \(credentials.deviceId).\(credentials.secret)")
    }

    func testCallRequiresAnObjectAndCorrelatesTheReply() throws {
        let id = UUID().uuidString
        XCTAssertNil(AIRelayCall("pong"))
        XCTAssertNil(AIRelayCall("""
        {"type":"call","id":"invalid","name":"get_accounts","arguments":{}}
        """))
        XCTAssertNil(AIRelayCall("""
        {"type":"call","id":"\(id)","name":"get_accounts","arguments":[]}
        """))
        let call = try XCTUnwrap(AIRelayCall("""
        {"type":"call","id":"\(id)","name":"get_accounts","arguments":{}}
        """))
        let wire = try call.reply(["content": [["type": "text", "text": "[]"]], "isError": false])
        let reply = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(wire.utf8)) as? [String: Any])
        XCTAssertEqual(reply["type"] as? String, "result")
        XCTAssertEqual(reply["id"] as? String, id)
        XCTAssertEqual((reply["result"] as? [String: Any])?["isError"] as? Bool, false)
    }

    func testOversizeReplyReturnsAnErrorWithoutReturningTheValue() throws {
        let id = UUID().uuidString
        let call = try XCTUnwrap(AIRelayCall("""
        {"type":"call","id":"\(id)","name":"get_accounts","arguments":{}}
        """))
        let wire = try call.reply(["content": [["type": "text", "text": String(repeating: "x", count: 524_288)]]])
        XCTAssertLessThan(wire.utf8.count, 512)
        let reply = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(wire.utf8)) as? [String: Any])
        XCTAssertEqual((reply["result"] as? [String: Any])?["isError"] as? Bool, true)
    }
}
