import CryptoKit
import XCTest

/// The extension's reading of a friend's message against Kotlin's: messages.json holds each kind sealed by KJB, with Android's words.
final class MessagesTest: XCTestCase {
    private struct Golden: Decodable {
        struct Case: Decodable {
            let what: String
            let box: String
            let item: Int
            let data: String
            let title: String?
            let body: String?
        }

        let items: [String]
        let inviteShownMs: Int64
        let messages: [Case]
    }

    func testEachMessageSaysWhatKotlinSaysOfIt() throws {
        let golden = try JSONDecoder().decode(Golden.self, from: Data(contentsOf: URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("messages.json")))
        let items = try golden.items.map { try JSONDecoder().decode(NotifyItem.self, from: Data($0.utf8)) }
        XCTAssertGreaterThan(golden.messages.count, 50)
        XCTAssertEqual(Inbox.inviteShown, golden.inviteShownMs)
        for one in golden.messages {
            let friend = try XCTUnwrap(items[one.item].friends.first { $0.box == one.box })
            var said: Message.Words?
            if case .notice(let words, _) = Message(one.data, from: friend, item: items[one.item]) { said = words }
            XCTAssertEqual(said?.title, one.title, one.what)
            XCTAssertEqual(said?.body, one.body, one.what)
        }
    }
}

/// Friends' mailboxes on a stand-in for Huddle's server, which answers as messages.ts does.
final class InboxTest: XCTestCase {
    static let key = Data(repeating: 7, count: 32)
    static func friends(_ names: String...) -> NotifyItem {
        let friends = names.map { NotifyItem.Friend(box: "in-\($0)", key: key.base64EncodedString().replacingOccurrences(of: "=", with: ""), name: $0, level: 6) }
        return NotifyItem(asks: true, friends: friends)
    }

    static func sealed(_ json: String, for box: String) throws -> String {
        let plain = Data(json.utf8) + [0x80] + Data(count: 1023 - json.utf8.count % 1024)
        let sealed = try AES.GCM.seal(plain, using: SymmetricKey(data: key), authenticating: Data([1] + box.utf8))
        return (Data([1]) + sealed.combined!).base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    static func song(_ title: String) -> String { #"{"v":1,"i":"m","t":1,"k":"share","c":{"k":"song","s":[{"t":"\#(title)","d":1}]}}"# }
    static func camp(_ type: String, _ id: Character = "a") -> String { #"{"v":1,"i":"m","t":1,"k":"signal","q":{"c":"\#(String(repeating: id, count: 22))","y":"\#(type)","s":{"t":"Salt Road","d":1},"r":1}}"# }
    static let play = #"{"v":1,"i":"m","t":1,"k":"play","s":{"t":"Salt Road","d":1}}"#

    private final class Mailboxes {
        var held: [(place: Int, box: String, sentAt: Int, data: String)] = []
        var asked: [[String: Any]] = []
        var page = 100
        /// The messages one answer holds at most, over all its mailboxes.
        var room = 1000

        func post(_ json: String, from name: String, ago: Int = 0) throws {
            held.append((held.count + 1, "in-\(name)", 1_000_000_000 - ago, try InboxTest.sealed(json, for: "in-\(name)")))
        }

        func answer(_ body: Data) throws -> Data {
            let ask = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? [String: Any])
            asked.append(ask)
            var left = room
            let mailboxes = try XCTUnwrap(ask["mailboxes"] as? [[String: String]]).map { one -> [String: Any] in
                let after = Int(one["after"] ?? "0")!
                let waiting = held.filter { $0.box == one["mailbox"] && $0.place > after }
                let handed = waiting.prefix(min(page, left))
                left -= handed.count
                return ["mailbox": one["mailbox"]!, "more": handed.count < waiting.count, "messages": handed.map { ["id": String($0.place), "kind": "card", "sentAt": $0.sentAt, "data": $0.data] as [String: Any] }]
            }
            return try JSONSerialization.data(withJSONObject: ["now": 1_000_000_000, "mailboxes": mailboxes])
        }
    }

    private let server = Mailboxes()
    private var pauses = 0

    /// `late` comes between the wake-up's first question and its second.
    private func newest(_ item: NotifyItem = friends("Kit", "Rook"), after read: Int64? = nil, late: @escaping () throws -> Void = {}) async throws -> Inbox.Newest {
        try await Inbox(item: item, post: server.answer, pause: { self.pauses += 1; try late() }).newest(after: read)
    }

    func testTheNewestShowsWhicheverFriendSentIt() async throws {
        try server.post(Self.song("Harbour Lights"), from: "Rook")
        try server.post(Self.song("Salt Road"), from: "Kit")
        var newest = try await newest()
        XCTAssertEqual(newest, Inbox.Newest(words: .init(title: "Kit sent you a song", body: "Salt Road"), read: 2))
        try server.post(Self.song("Low Tide"), from: "Rook")
        newest = try await self.newest()
        XCTAssertEqual(newest.words, .init(title: "Rook sent you a song", body: "Low Tide"))
    }

    func testTheNextWakeUpShowsWhatIsNewAndNeverAnOlderOneInItsPlace() async throws {
        try server.post(Self.song("Harbour Lights"), from: "Kit")
        let first = try await newest()
        try server.post(Self.song("Salt Road"), from: "Kit")
        let second = try await newest(after: first.read)
        XCTAssertEqual(second, Inbox.Newest(words: .init(title: "Kit sent you a song", body: "Salt Road"), read: 2))
        // One a newer KJB sends, which this one can't name.
        try server.post(#"{"v":2}"#, from: "Rook")
        let third = try await newest(after: second.read)
        XCTAssertEqual(third, Inbox.Newest(words: nil, read: 3))
    }

    func testAWakeUpWithNothingNewShowsTheNewestAgain() async throws {
        try server.post(Self.song("Harbour Lights"), from: "Kit")
        try server.post(Self.song("Salt Road"), from: "Kit")
        let first = try await newest()
        // What wakes no phone came since.
        try server.post(Self.play, from: "Rook")
        try server.post(Self.camp("join"), from: "Rook")
        let again = try await newest(after: first.read)
        XCTAssertEqual(again, Inbox.Newest(words: .init(title: "Kit sent you a song", body: "Salt Road"), read: 4))
        // A server that counts from the start again.
        let later = try await newest(after: 900)
        XCTAssertEqual(later, again)
    }

    func testAMessageThatComesAfterItsWakeUpIsWaitedForOnce() async throws {
        let first = try await newest { try self.server.post(Self.song("Harbour Lights"), from: "Kit") }
        XCTAssertEqual(first, Inbox.Newest(words: .init(title: "Kit sent you a song", body: "Harbour Lights"), read: 1))
        XCTAssertEqual(pauses, 1)

        // Behind more than one page of what wakes no phone.
        server.page = 2
        for _ in 1...5 { try server.post(Self.play, from: "Kit") }
        let second = try await newest(after: first.read) { try self.server.post(Self.song("Salt Road"), from: "Kit") }
        XCTAssertEqual(second, Inbox.Newest(words: .init(title: "Kit sent you a song", body: "Salt Road"), read: 7))
        XCTAssertEqual(pauses, 2)

        try server.post(Self.song("Low Tide"), from: "Rook")
        let third = try await newest(after: second.read)
        XCTAssertEqual(third.words?.body, "Low Tide")
        XCTAssertEqual(pauses, 2, "one that is there is shown at once")

        server.held = []
        let none = try await newest()
        XCTAssertNil(none.words)
        XCTAssertEqual(pauses, 3)
    }

    func testACampThatIsOverOrOldIsNotShown() async throws {
        try server.post(Self.camp("invite"), from: "Kit")
        var newest = try await newest()
        XCTAssertEqual(newest.words, .init(title: "Kit started a Camp. Join?", body: "Salt Road"))
        try server.post(Self.camp("end", "b"), from: "Kit")
        newest = try await self.newest()
        XCTAssertNotNil(newest.words, "another Camp's end")
        try server.post(Self.camp("end"), from: "Kit")
        newest = try await self.newest()
        XCTAssertNil(newest.words)
        try server.post(Self.song("Low Tide"), from: "Rook")
        try server.post(Self.camp("invite"), from: "Kit")
        newest = try await self.newest()
        XCTAssertEqual(newest.words?.title, "Kit started a Camp. Join?", "open to you again")
        try server.post(Self.camp("end"), from: "Kit")
        newest = try await self.newest()
        XCTAssertEqual(newest.words?.body, "Low Tide", "the next newest in its place")

        server.held = []
        try server.post(Self.camp("invite"), from: "Kit", ago: 6 * 60 * 60 * 1000)
        newest = try await self.newest()
        XCTAssertNil(newest.words)
        try server.post(Self.camp("invite"), from: "Kit", ago: 6 * 60 * 60 * 1000 - 1)
        newest = try await self.newest()
        XCTAssertNotNil(newest.words)
        try server.post(Self.song("Harbour Lights"), from: "Kit", ago: 6 * 60 * 60 * 1000 + 1)
        newest = try await self.newest()
        XCTAssertNotNil(newest.words, "a song waits as long as it takes")
    }

    func testANewInviteToACampThatEndedForYouBeforeIsShown() async throws {
        try server.post(Self.camp("invite"), from: "Kit")
        try server.post(Self.camp("end"), from: "Kit")
        try server.post(Self.camp("invite"), from: "Kit")
        var newest = try await newest(after: 1)
        XCTAssertEqual(newest, Inbox.Newest(words: .init(title: "Kit started a Camp. Join?", body: "Salt Road"), read: 3))

        // Handed over: Kit ends it for those not in it, and Rook, its host now, asks you again.
        server.held = []
        try server.post(Self.camp("end"), from: "Kit")
        try server.post(Self.camp("invite"), from: "Rook")
        newest = try await self.newest()
        XCTAssertEqual(newest.words?.title, "Rook started a Camp. Join?")
    }

    func testNothingAfterAGoodbyeIsRead() async throws {
        try server.post(#"{"v":1,"i":"m","t":1,"k":"bye"}"#, from: "Kit")
        try server.post(Self.song("Harbour Lights"), from: "Kit")
        let newest = try await newest()
        XCTAssertNil(newest.words)
    }

    func testEveryPageIsReadAndPlaysAreLeftToKJB() async throws {
        server.page = 2
        server.room = 3
        for _ in 1...3 { try server.post(Self.play, from: "Kit") }
        for title in ["Harbour Lights", "Low Tide", "Salt Road"] { try server.post(Self.song(title), from: "Rook") }
        let newest = try await newest()
        XCTAssertEqual(newest.words?.body, "Salt Road")
        XCTAssertGreaterThan(server.asked.count, 1)
        for ask in server.asked {
            XCTAssertEqual(Set(ask.keys), ["mailboxes", "acks"], "a wait or an ack would change what KJB finds")
            XCTAssertEqual(ask["acks"] as? [String], ["plays"])
        }
    }

    func testMoreFriendsThanOneCallTakesAreAskedInSeveral() async throws {
        let friends = (1...65).map { NotifyItem.Friend(box: "in-\($0)", key: "", name: "\($0)", level: 6) }
        _ = try await newest(NotifyItem(asks: true, friends: friends))
        XCTAssertEqual(server.asked.map { ($0["mailboxes"] as? [Any])?.count }, [64, 1, 64, 1], "asked, and once more as nothing came")
    }

    func testAServerThatAlwaysHasMoreIsLeft() async throws {
        server.room = 0
        try server.post(Self.song("Harbour Lights"), from: "Kit")
        do {
            _ = try await newest()
            XCTFail("read")
        } catch is Inbox.Unread {}
        XCTAssertEqual(server.asked.count, 10)
    }

    func testAMessageWhoseIdIsNoNumberIsLeftOutAlone() async throws {
        for title in ["Harbour Lights", "Salt Road", "Low Tide", "Salt Road"] { try server.post(Self.song(title), from: "Kit") }
        let inbox = Inbox(item: Self.friends("Kit"), post: { body in
            Data(String(decoding: try self.server.answer(body), as: UTF8.self).replacingOccurrences(of: #""id":"2""#, with: #""id":"x""#).replacingOccurrences(of: #""id":"4""#, with: #""id":"4x""#).utf8)
        }, pause: {})
        var newest = try await inbox.newest(after: nil)
        XCTAssertEqual(newest, Inbox.Newest(words: .init(title: "Kit sent you a song", body: "Low Tide"), read: 3))
        server.held.removeAll { $0.place != 2 }
        newest = try await inbox.newest(after: nil)
        XCTAssertEqual(newest, Inbox.Newest(words: nil, read: 0))
    }

    func testAnAnswerThatIsNotHuddlesIsNone() async throws {
        for text in ["", "{}", "[]", #"{"now":1,"mailboxes":[{"mailbox":"in-Kit","more":false,"messages":[{"id":"1","data":""}]}]}"#] {
            do {
                _ = try await Inbox(item: Self.friends("Kit"), post: { _ in Data(text.utf8) }).newest(after: nil)
                XCTFail(text)
            } catch {}
        }
    }
}
