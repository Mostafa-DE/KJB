import Foundation

/// What waits for this iPhone on Huddle's server, never acknowledged: KJB finds all of it when it opens.
struct Inbox {
    /// Nil shows the server's own words. `read` is the newest message's place, to read on from the next time.
    struct Newest: Equatable {
        let words: Message.Words?
        let read: Int64
    }

    /// Too much waits, or the answer is not Huddle's.
    struct Unread: Error {}

    let item: NotifyItem
    /// POSTs a body to messages/inbox and gives the answer's.
    let post: (Data) async throws -> Data
    /// Before the inbox is asked once more, as a wake-up may be here before its message can be read.
    var pause: () async throws -> Void = { try await Task.sleep(nanoseconds: 2_000_000_000) }

    /// INVITE_SHOWN_MS (PushNotice.kt), which MessagesTest holds it to.
    static let inviteShown: Int64 = 6 * 60 * 60 * 1000

    /// The newest message that shows a notification among those that came after `read`. With none come since that wakes a phone, as when
    /// the last wake-up already showed the one this is for: the newest there is, which this one then shows again.
    func newest(after read: Int64?) async throws -> Newest {
        var came = try await waiting(after: read)
        if !came.contains(where: \.wakes) {
            try await pause()
            came = try await waiting(after: read)
        }
        if read != nil, !came.contains(where: \.wakes) { came = try await waiting(after: nil) }
        // A Camp may end for you and invite you again: only an end after the invite is its end.
        let ended = Dictionary(came.compactMap { one -> (String, Int64)? in if case .end(let camp) = one.message { (camp, one.place) } else { nil } }, uniquingKeysWith: max)
        let shown = came.sorted { $0.place > $1.place }.lazy.compactMap { one -> Message.Words? in
            guard case .notice(let words, let camp) = one.message else { return nil }
            // As long as Android shows an invite, and not once its Camp is over.
            if let camp, ended[camp] ?? 0 > one.place || one.age >= Inbox.inviteShown { return nil }
            return words
        }
        return Newest(words: shown.first, read: came.map(\.place).max() ?? read ?? 0)
    }

    private struct Came {
        /// The server's own number for it: a later message's is higher, whichever friend sent it.
        let place: Int64
        /// By the server's clock, in ms.
        let age: Int64
        let message: Message

        var wakes: Bool {
            switch message {
            case .notice, .none: true
            case .end, .bye, .quiet: false
            }
        }
    }

    private func waiting(after read: Int64?) async throws -> [Came] {
        var came: [Came] = []
        // One call takes 64 mailboxes at most.
        for start in stride(from: 0, to: item.friends.count, by: 64) {
            let friends = item.friends[start..<min(start + 64, item.friends.count)]
            var asking = Dictionary(friends.map { ($0.box, read.map(String.init)) }) { $1 }
            var pages = 0
            while !asking.isEmpty {
                pages += 1
                guard pages <= 10 else { throw Unread() }
                let mailboxes = asking.map { box, after in ["mailbox": box].merging(after.map { ["after": $0] } ?? [:]) { $1 } }
                // Without "acks" the server deletes the plays before each "after" (messages.ts, deleteReadPlays).
                let body = try JSONSerialization.data(withJSONObject: ["mailboxes": mailboxes, "acks": ["plays"]])
                let answer = try JSONDecoder().decode(Answer.self, from: await post(body))
                var more: [String: String?] = [:]
                for mailbox in answer.mailboxes {
                    guard asking.keys.contains(mailbox.mailbox), let friend = friends.last(where: { $0.box == mailbox.mailbox }) else { continue }
                    var left = false
                    for one in mailbox.messages {
                        guard let place = Int64(one.id) else { throw Unread() }
                        let message = Message(one.data, from: friend, item: item)
                        came.append(Came(place: place, age: answer.now - one.sentAt, message: message))
                        if case .bye = message { left = true; break }
                    }
                    if mailbox.more, !left {
                        // A page of none with more to come is an answer already full: asked again from the same place.
                        more[mailbox.mailbox] = .some(mailbox.messages.last?.id ?? asking[mailbox.mailbox] ?? nil)
                    }
                }
                asking = more
            }
        }
        return came
    }

    private struct Answer: Decodable {
        struct Mailbox: Decodable {
            struct One: Decodable {
                let id: String
                let sentAt: Int64
                let data: String
            }

            let mailbox: String
            let messages: [One]
            let more: Bool
        }

        let now: Int64
        let mailboxes: [Mailbox]
    }
}
