import Foundation
import UserNotifications

/// Runs for each wake-up of a friend's, also with KJB closed: says what came where it can, in Android's words, and shows the server's
/// own words where it can't. It changes nothing on the server or of KJB's, and logs nothing.
final class NotificationService: UNNotificationServiceExtension {
    /// iOS gives about 30 s.
    static let seconds: TimeInterval = 20

    let read: (_ after: Int64?) async throws -> Inbox.Newest?
    let place: UserDefaults
    private let seconds: TimeInterval
    private var showing: Showing?

    override convenience init() {
        self.init(read: { after in
            guard let item = NotifyItem.read(), let server = Server(Bundle.main) else { return nil }
            return try await Inbox(item: item, post: server.post).newest(after: after)
        }, place: .standard)
    }

    init(read: @escaping (_ after: Int64?) async throws -> Inbox.Newest?, place: UserDefaults, seconds: TimeInterval = NotificationService.seconds) {
        self.read = read
        self.place = place
        self.seconds = seconds
        super.init()
    }

    override func didReceive(_ request: UNNotificationRequest, withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void) {
        let showing = Showing(content: request.content, show: contentHandler)
        self.showing = showing
        let (read, place) = (read, place)
        let reading = Task {
            let newest = try? await read(place.object(forKey: "read") as? Int64)
            // Kept only if its words show, so what time ran out for comes with the next wake-up, and before they do: iOS may stop the
            // extension then.
            showing.finish(newest?.words) { if let newest { place.set(newest.read, forKey: "read") } }
        }
        DispatchQueue.global().asyncAfter(deadline: .now() + seconds) {
            if showing.finish(nil) { reading.cancel() }
        }
    }

    override func serviceExtensionTimeWillExpire() {
        showing?.finish(nil)
    }

    /// One notification, shown once: by whoever is first.
    private final class Showing: @unchecked Sendable {
        private let lock = NSLock()
        private let content: UNNotificationContent
        private var show: ((UNNotificationContent) -> Void)?

        init(content: UNNotificationContent, show: @escaping (UNNotificationContent) -> Void) {
            self.content = content
            self.show = show
        }

        /// Shows `words`, or the server's own for nil, after `first`; false, and neither, when it was shown before.
        @discardableResult
        func finish(_ words: Message.Words?, first: () -> Void = {}) -> Bool {
            lock.lock()
            let show = show
            self.show = nil
            lock.unlock()
            guard let show else { return false }
            first()
            if let words, let said = content.mutableCopy() as? UNMutableNotificationContent {
                said.title = words.title
                said.body = words.body
                show(said)
            } else {
                show(content)
            }
            return true
        }
    }
}

/// Huddle's server, asked as HuddleClient.kt asks it.
struct Server {
    struct Refused: Error {}

    let url: URL
    let agent: String
    /// For a whole request with its answer.
    var seconds: TimeInterval = 8

    /// The host and version of the build, as KJB has them (project.yml).
    init?(_ bundle: Bundle) {
        guard let host = bundle.object(forInfoDictionaryKey: "KJBHuddleHost") as? String, !host.isEmpty, let url = URL(string: "https://\(host)") else { return nil }
        let version = bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        self.init(url: url, agent: "KJB/\(version) ( https://github.com/Mostafa-DE/KJB )")
    }

    init(url: URL, agent: String, seconds: TimeInterval = 8) {
        self.url = url
        self.agent = agent
        self.seconds = seconds
    }

    func post(_ body: Data) async throws -> Data {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForResource = seconds
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url.appending(path: "api/v1/messages/inbox"))
        request.httpMethod = "POST"
        request.httpBody = body
        for (name, value) in ["Content-Type": "application/json", "Accept": "application/json", "User-Agent": agent] { request.setValue(value, forHTTPHeaderField: name) }
        let (bytes, response) = try await session.bytes(for: request, delegate: Straight())
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw Refused() }
        var answer = Data()
        for try await byte in bytes {
            // The server's own is about 1 MiB at most (HuddleClient.kt).
            guard answer.count < 2 * 1024 * 1024 else { throw Refused() }
            answer.append(byte)
        }
        return answer
    }

    /// Follows no redirect.
    private final class Straight: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest) async -> URLRequest? { nil }
    }
}
