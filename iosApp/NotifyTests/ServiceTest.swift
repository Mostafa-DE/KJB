import Network
import UserNotifications
import XCTest

/// The whole extension over a made-up server on this machine, in KJB.
final class ServiceTest: XCTestCase {
    private let server = LoopbackServer()
    private let place = UserDefaults(suiteName: "ServiceTest")!
    private let fixed: UNNotificationContent = {
        let content = UNMutableNotificationContent()
        content.title = "KJB"
        content.body = "Your friends sent something. Open KJB to see it."
        content.sound = .default
        return content
    }()

    override func setUp() async throws {
        place.removePersistentDomain(forName: "ServiceTest")
        try await server.start()
    }

    override func tearDown() { server.stop() }

    private func service(seconds: TimeInterval = NotificationService.seconds, request: TimeInterval = 8) -> NotificationService {
        let huddle = Server(url: URL(string: "http://127.0.0.1:\(server.port)")!, agent: "KJB/4.7.0 ( https://github.com/Mostafa-DE/KJB )", seconds: request)
        return NotificationService(read: { try await Inbox(item: InboxTest.friends("Kit"), post: huddle.post).newest(after: $0) }, place: place, seconds: seconds)
    }

    /// What `service` shows for one wake-up, and how often.
    private func shown(_ service: NotificationService, within: TimeInterval = 15, meanwhile: () -> Void = {}) -> UNNotificationContent? {
        var shown: [UNNotificationContent] = []
        let answered = expectation(description: "shown")
        service.didReceive(UNNotificationRequest(identifier: "kjb", content: fixed, trigger: nil)) { content in
            DispatchQueue.main.async {
                shown.append(content)
                if shown.count == 1 { answered.fulfill() }
            }
        }
        meanwhile()
        wait(for: [answered], timeout: within)
        RunLoop.main.run(until: Date().addingTimeInterval(0.2))
        XCTAssertEqual(shown.count, 1)
        return shown.first
    }

    private func inbox(_ messages: (place: Int, json: String)...) throws -> Data {
        let list = try messages.map { #"{"id":"\#($0.place)","kind":"card","sentAt":5,"data":"\#(try InboxTest.sealed($0.json, for: "in-Kit"))"}"# }.joined(separator: ",")
        return Data(#"{"now":9,"mailboxes":[{"mailbox":"in-Kit","more":false,"messages":[\#(list)]}]}"#.utf8)
    }

    func testAWakeUpSaysWhatCameAndTheNextOneWhatCameSince() throws {
        server.answer = .init(body: try inbox((3, InboxTest.camp("invite")), (4, InboxTest.song("Harbour Lights"))))
        let first = shown(service())
        XCTAssertEqual(first?.title, "Kit sent you a song")
        XCTAssertEqual(first?.body, "Harbour Lights")
        XCTAssertEqual(first?.sound, .default)

        server.answer = .init(body: try inbox((7, InboxTest.camp("invite"))))
        let next = shown(service())
        XCTAssertEqual(next?.title, "Kit started a Camp. Join?")
        XCTAssertEqual(next?.body, "Salt Road")

        XCTAssertEqual(server.asked.map(\.line), Array(repeating: "POST /api/v1/messages/inbox HTTP/1.1", count: 2), "nothing but the inbox is asked, so nothing is acknowledged")
        XCTAssertTrue(server.asked.allSatisfy { $0.head.contains("User-Agent: KJB/4.7.0 ( https://github.com/Mostafa-DE/KJB )") && $0.head.contains("Content-Type: application/json") })
        let bodies = server.asked.map { try? JSONSerialization.jsonObject(with: $0.body) as? NSDictionary }
        XCTAssertEqual(bodies, [["mailboxes": [["mailbox": "in-Kit"]], "acks": ["plays"]], ["mailboxes": [["mailbox": "in-Kit", "after": "4"]], "acks": ["plays"]]])
    }

    func testTheServersOwnWordsShowForEachAnswerThatIsNone() throws {
        let song = try inbox((4, InboxTest.song("Harbour Lights")))
        let answers: [(String, LoopbackServer.Answer)] = [
            ("an error", .init(status: "500 Internal Server Error", body: song)),
            ("a restart", .init(status: "502 Bad Gateway", body: song)),
            ("too many", .init(status: "429 Too Many Requests", body: song)),
            ("another place", .init(status: "307 Temporary Redirect", headers: ["Location: /elsewhere"], body: song)),
            ("a page", .init(body: Data("<html></html>".utf8))),
            ("nothing", .init(body: Data())),
            ("a huge answer", .init(body: Data(repeating: 0x20, count: 2 * 1024 * 1024) + song)),
            ("none that shows", .init(body: try inbox((4, InboxTest.camp("join"))))),
            ("no answer at all", .init(body: nil)),
        ]
        for (what, answer) in answers {
            server.asked = []
            server.answer = answer
            XCTAssertEqual(shown(service(request: 2)), fixed, what)
            XCTAssertEqual(server.asked.count, what == "none that shows" ? 2 : 1, what)
        }
        server.stop()
        XCTAssertEqual(shown(service()), fixed, "no server")
    }

    func testAServerTooSlowIsLeftInTimeAndWhatCameShowsWithTheNextWakeUp() throws {
        server.answer = .init(body: try inbox((4, InboxTest.song("Harbour Lights"))), after: 2)
        let began = Date()
        XCTAssertEqual(shown(service(seconds: 0.5)), fixed)
        XCTAssertLessThan(Date().timeIntervalSince(began), 2)
        XCTAssertEqual(shown(service(request: 0.5)), fixed, "one request")

        let service = service()
        XCTAssertEqual(shown(service) { service.serviceExtensionTimeWillExpire() }, fixed, "iOS's own time is over")
        RunLoop.main.run(until: Date().addingTimeInterval(2.5))
        XCTAssertNil(place.object(forKey: "read"))
        server.answer.after = 0
        XCTAssertEqual(shown(self.service())?.body, "Harbour Lights")
    }

    func testAMessageThatComesASecondAfterItsWakeUpIsShown() throws {
        server.answer = .init(body: try inbox())
        let late = try inbox((4, InboxTest.song("Harbour Lights")))
        XCTAssertEqual(shown(service()) { DispatchQueue.main.asyncAfter(deadline: .now() + 1) { self.server.answer = .init(body: late) } }?.body, "Harbour Lights")
        XCTAssertEqual(server.asked.count, 2)
    }

    func testTimeThatRunsOutBeforeTheSecondQuestionEndsItThere() throws {
        server.answer = .init(body: try inbox())
        let began = Date()
        XCTAssertEqual(shown(service(seconds: 1)), fixed)
        XCTAssertLessThan(Date().timeIntervalSince(began), 2)
        RunLoop.main.run(until: Date().addingTimeInterval(2.5))
        XCTAssertEqual(server.asked.count, 1)
        XCTAssertNil(place.object(forKey: "read"))
        XCTAssertLessThanOrEqual(NotificationService.seconds, 20)
    }

    func testWithNothingKeptByKJBTheServersOwnWordsShow() {
        XCTAssertEqual(shown(NotificationService(read: { _ in nil }, place: place)), fixed)
        XCTAssertNil(place.object(forKey: "read"))
    }

    func testTheItemIsWrittenChangedReadAndTakenAwayInThisPhonesKeychain() throws {
        let service = "app.lyrify.kjb.notifytests"
        XCTAssertTrue(NotifyItem.put(nil, service: service), "none there")
        XCTAssertNil(NotifyItem.read(service: service))
        XCTAssertTrue(NotifyItem.put(#"{"openCamps":true,"asks":false,"friends":[]}"#, service: service))
        XCTAssertTrue(NotifyItem.put(#"{"openCamps":false,"asks":true,"friends":[{"box":"in-Kit","key":"k","name":"Kit","level":7}]}"#, service: service))
        let item = try XCTUnwrap(NotifyItem.read(service: service))
        XCTAssertEqual(item.friends.map(\.name), ["Kit"])
        XCTAssertFalse(item.openCamps)

        var found: CFTypeRef?
        let all: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrSynchronizable: kSecAttrSynchronizableAny, kSecMatchLimit: kSecMatchLimitAll, kSecReturnAttributes: true]
        XCTAssertEqual(SecItemCopyMatching(all as CFDictionary, &found), errSecSuccess)
        let kept = try XCTUnwrap(found as? [[String: Any]])
        XCTAssertEqual(kept.count, 1)
        XCTAssertEqual(kept[0][kSecAttrAccessible as String] as? String, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly as String)
        XCTAssertNotEqual(kept[0][kSecAttrSynchronizable as String] as? Bool, true)

        XCTAssertTrue(NotifyItem.put(nil, service: service))
        XCTAssertNil(NotifyItem.read(service: service))
    }

    func testTheExtensionIsInKJBAndAsksNoLiveServerHere() throws {
        let built = try XCTUnwrap(Bundle.main.builtInPlugInsURL.flatMap { Bundle(url: $0.appendingPathComponent("KJBNotify.appex")) })
        XCTAssertEqual(built.bundleIdentifier, "app.lyrify.kjb.notify")
        let ours = try XCTUnwrap(built.object(forInfoDictionaryKey: "NSExtension") as? [String: Any])
        XCTAssertEqual(ours["NSExtensionPointIdentifier"] as? String, "com.apple.usernotifications.service")
        XCTAssertEqual(ours["NSExtensionPrincipalClass"] as? String, "KJBNotify.NotificationService")
        XCTAssertNotNil(built.url(forResource: "PrivacyInfo", withExtension: "xcprivacy"))
        XCTAssertEqual(built.object(forInfoDictionaryKey: "CFBundleVersion") as? String, Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String)
        let huddle = try XCTUnwrap(Server(built))
        XCTAssertEqual(huddle.url.absoluteString, "https://huddle.invalid")
        XCTAssertEqual(huddle.agent, "KJB/0.1.0 ( https://github.com/Mostafa-DE/KJB )")
    }
}

/// Plain HTTP on 127.0.0.1, one answer for every request, all of them noted. Used on the main thread but for the server's own.
private final class LoopbackServer {
    struct Asked {
        let line: String
        let head: String
        let body: Data
    }

    struct Answer {
        var status = "200 OK"
        var headers: [String] = []
        /// Nil closes without a word.
        var body: Data?
        var after: TimeInterval = 0
    }

    private let queue = DispatchQueue(label: "LoopbackServer")
    private let lock = NSLock()
    private var listener: NWListener?
    private var heard: [Asked] = []
    private var says = Answer()
    private(set) var port: UInt16 = 0

    var asked: [Asked] {
        get { lock.withLock { heard } }
        set { lock.withLock { heard = newValue } }
    }

    var answer: Answer {
        get { lock.withLock { says } }
        set { lock.withLock { says = newValue } }
    }

    func start() async throws {
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        let listener = try NWListener(using: parameters)
        self.listener = listener
        listener.newConnectionHandler = { [weak self] connection in
            guard let self else { return }
            connection.start(queue: self.queue)
            self.receive(connection, Data())
        }
        port = await withCheckedContinuation { up in
            listener.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    listener.stateUpdateHandler = nil
                    up.resume(returning: listener.port?.rawValue ?? 0)
                case .failed, .cancelled:
                    listener.stateUpdateHandler = nil
                    up.resume(returning: 0)
                default: break
                }
            }
            listener.start(queue: queue)
        }
        XCTAssertNotEqual(port, 0, "no server")
    }

    func stop() { listener?.cancel() }

    private func receive(_ connection: NWConnection, _ before: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { data, _, done, error in
            let all = before + (data ?? Data())
            if let end = all.range(of: Data("\r\n\r\n".utf8)) {
                let head = String(decoding: all[..<end.lowerBound], as: UTF8.self)
                let length = head.components(separatedBy: "\r\n").first { $0.lowercased().hasPrefix("content-length:") }.flatMap { Int($0.dropFirst(15).trimmingCharacters(in: .whitespaces)) } ?? 0
                if all.count - end.upperBound >= length {
                    self.asked.append(Asked(line: head.components(separatedBy: "\r\n")[0], head: head, body: Data(all[end.upperBound...])))
                    let answer = self.answer
                    self.queue.asyncAfter(deadline: .now() + answer.after) { self.send(answer, connection) }
                    return
                }
            }
            if done || error != nil { connection.cancel() } else { self.receive(connection, all) }
        }
    }

    private func send(_ answer: Answer, _ connection: NWConnection) {
        guard let body = answer.body else { return connection.cancel() }
        let head = (["HTTP/1.1 \(answer.status)", "Content-Length: \(body.count)", "Connection: close"] + answer.headers).joined(separator: "\r\n") + "\r\n\r\n"
        connection.send(content: Data(head.utf8) + body, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in connection.cancel() })
    }
}
