import CryptoKit
import Foundation

/// A friend's message as far as a notification goes, read as Kotlin reads it: Messages.decode (Cards.kt), noticeOf (PushNotice.kt)
/// and Android's words (HuddlePush.kt, strings_huddle.xml). NotifyTests/messages.json, which NotifyGoldenTest.kt makes, holds both to
/// the same answers.
enum Message {
    /// A notification's title and text.
    struct Words: Equatable {
        let title: String
        let body: String
    }

    /// One Android shows, in its words; `camp` for a Camp's invite.
    case notice(Words, camp: String?)
    /// One the server wakes a phone for that shows nothing, or none this KJB can read.
    case none
    /// A Camp's end.
    case end(camp: String)
    /// Their last word: what came after it is never read.
    case bye
    /// One the server wakes no phone for.
    case quiet

    init(_ data: String, from friend: NotifyItem.Friend, item: NotifyItem) {
        self = Message.open(data, friend).flatMap { Message.read($0, friend, item) } ?? .none
    }

    /// The JSON in a sealed box: HuddleCrypto.open, then the padding off.
    private static func open(_ data: String, _ friend: NotifyItem.Friend) -> [String: Any]? {
        guard let key = bytes(friend.key), key.count == 32, let box = bytes(data), box.first == 1, box.count >= 29,
              let sealed = try? AES.GCM.SealedBox(combined: box.dropFirst()),
              let plain = try? AES.GCM.open(sealed, using: SymmetricKey(data: key), authenticating: Data([1] + friend.box.utf8)),
              let end = plain.lastIndex(where: { $0 != 0 }), plain[end] == 0x80
        else { return nil }
        return (try? JSONSerialization.jsonObject(with: plain[..<end])) as? [String: Any]
    }

    private static func read(_ root: [String: Any], _ friend: NotifyItem.Friend, _ item: NotifyItem) -> Message? {
        guard whole(root["v"]) == 1, root["i"] is String, whole(root["t"]) != nil else { return nil }
        switch root["k"] as? String {
        case "share": return (root["c"] as? [String: Any]).flatMap { card($0, friend) }
        case "signal": return (root["q"] as? [String: Any]).flatMap { signal($0, friend, item) }
        case "bye": return .bye
        case "play", "profile", "now", "camp", "react": return .quiet
        default: return nil
        }
    }

    private static func card(_ card: [String: Any], _ friend: NotifyItem.Friend) -> Message? {
        guard let songs = card["s"] as? [Any], !songs.isEmpty else { return nil }
        let read = songs.compactMap { ($0 as? [String: Any]).flatMap(Song.init) }
        guard read.count == songs.count else { return nil }
        // A Camp's song file is the Camp's to fetch, not a song sent to you.
        if id((card["f"] as? [String: Any])?["c"]) != nil { return nil }
        let title: String
        switch card["k"] as? String {
        case "song": title = "\(friend.name) sent you a song"
        case "album": title = "\(friend.name) sent you an album"
        case "playlist": title = "\(friend.name) sent you a playlist"
        default: return nil
        }
        let lines = [clip(card["n"], 200) ?? read[0].title, clip(card["m"], 500)]
        return .notice(Words(title: title, body: lines.compactMap { $0 }.joined(separator: "\n")), camp: nil)
    }

    private static func signal(_ signal: [String: Any], _ friend: NotifyItem.Friend, _ item: NotifyItem) -> Message? {
        let song = (signal["s"] as? [String: Any]).flatMap(Song.init)
        let camp = id(signal["c"])
        let file = id(signal["g"])
        switch signal["y"] as? String {
        case "invite":
            guard let camp, let song, whole(signal["r"]) != nil else { return nil }
            // From a KJB before 4.4 this phone can't join it; an open Camp's only with "Friends' open Camps" on.
            let open = ["ask", "free"].contains(signal["j"] as? String)
            guard friend.level >= 4, !open || item.openCamps else { return nil }
            return .notice(Words(title: "\(friend.name) started a Camp. Join?", body: song.title), camp: camp)
        case "resend":
            guard let song, file != nil, let hash = signal["h"] as? String, hash.wholeMatch(of: #/[A-Za-z0-9:._-]{1,128}/#) != nil else { return nil }
            return .notice(Words(title: "\(friend.name) asks for \(song.title) again", body: song.artist ?? ""), camp: nil)
        case "want":
            // With "Song requests from friends" on Ask me. One that names a file answers a card on request, never an ask.
            guard let song, file == nil, item.asks else { return nil }
            return .notice(Words(title: "\(friend.name) wants your copy of \(song.title)", body: song.artist ?? ""), camp: nil)
        case "end": return camp.map { .end(camp: $0) }
        case "have": return nil
        // A type a newer KJB tells may wake too, but these come many to a Camp.
        default: return .quiet
        }
    }

    private struct Song {
        let title: String
        let artist: String?

        init?(_ json: [String: Any]) {
            guard json["t"] is String, let length = whole(json["d"]), length >= 0 else { return nil }
            title = clip(json["t"], 200) ?? ""
            artist = clip(json["a"], 200)
        }
    }

    /// A number without a fraction; `true` is none.
    private static func whole(_ value: Any?) -> Int64? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        return Int64(exactly: number)
    }

    private static func id(_ value: Any?) -> String? {
        (value as? String).flatMap { $0.wholeMatch(of: #/[A-Za-z0-9_-]{22}/#) == nil ? nil : $0 }
    }

    /// Base64url without padding.
    private static func bytes(_ text: String) -> Data? {
        let plain = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        return Data(base64Encoded: plain + String(repeating: "=", count: (4 - plain.utf8.count % 4) % 4))
    }

    /// Cards.kt's shown and clip: no control characters nor marks that reorder what follows, trimmed, at most `max` UTF-16 units and
    /// never half a character; nil when nothing is left.
    private static func clip(_ value: Any?, _ max: Int) -> String? {
        guard let text = value as? String else { return nil }
        func trimmed(_ units: ArraySlice<UInt16>) -> ArraySlice<UInt16> {
            guard let first = units.firstIndex(where: { !space($0) }), let last = units.lastIndex(where: { !space($0) }) else { return [] }
            return units[first...last]
        }
        var units = trimmed(text.utf16.filter { !($0 < 0x20 || 0x7F...0x9F ~= $0 || 0x202A...0x202E ~= $0 || 0x2066...0x2069 ~= $0) }[...])
        if units.count > max {
            units = units.prefix(max)
            if let last = units.last, 0xD800...0xDBFF ~= last { units.removeLast() }
            units = trimmed(units)
        }
        return units.isEmpty ? nil : String(decoding: units, as: UTF16.self)
    }

    /// Kotlin's isWhitespace, without the control characters gone by then.
    private static func space(_ unit: UInt16) -> Bool {
        [0x20, 0xA0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000].contains(unit) || 0x2000...0x200A ~= unit
    }
}
