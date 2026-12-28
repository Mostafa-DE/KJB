import FirebaseCore
import FirebaseMessaging
import Shared
import SwiftUI
import UIKit

// Swift only where Kotlin cannot be (lyrify-bench handoff/ios/design.md 6.3): the app entry, the links iOS opens KJB with and
// Firebase for the wake-up address. The screen is :shared-ui's MainViewController.
@main
struct KJBApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var delegate

    var body: some Scene {
        WindowGroup {
            ComposeView().ignoresSafeArea()
                // A Huddle invite link, KJB open or not: a URL from another app, a browsing activity from the camera's QR code.
                .onOpenURL { MainViewControllerKt.openLink(link: $0.absoluteString) }
                .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                    if let link = activity.webpageURL { MainViewControllerKt.openLink(link: link.absoluteString) }
                }
        }
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    private let firebase = HuddleFirebase()

    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        // Huddle starts with KJB, as Android's MainActivity starts it; Firebase and Apple's push only once it has a friend.
        HuddleGraph_iosKt.startHuddle(firebase: firebase, keys: HuddleKeys())
        PlayerGraph_iosKt.startPlayer()
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        firebase.registered(deviceToken)
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        firebase.registered(nil)
    }
}

/// Where Kotlin keeps what the notification extension reads (NotifyKeys.kt).
final class HuddleKeys: NSObject, NotifyKeys {
    func put(item: String?) -> Bool { NotifyItem.put(item) }
}

/// Firebase Messaging as Kotlin asks for it (SwiftTokens.kt). Kotlin asks from threads of its own; each step is asked for on the main one, and Firebase may answer on any.
final class HuddleFirebase: NSObject, SwiftFirebase, MessagingDelegate {
    private var started = false
    /// Apple's token come before the start: Messaging can't be asked till then.
    private var early: Data?
    /// Kotlin's try under way: it makes one at a time, and has given up the one before.
    private var registering: ((KotlinBoolean) -> Void)?

    func start(answer: @escaping (KotlinBoolean) -> Void) {
        DispatchQueue.main.async {
            // Only the signed build carries the config (the sign job adds it). Started twice or without one, Firebase ends the app.
            if !self.started, let options = FirebaseOptions.defaultOptions() {
                FirebaseApp.configure(options: options)
                Messaging.messaging().delegate = self
                if let early = self.early { Messaging.messaging().apnsToken = early }
                self.started = true
            }
            answer(KotlinBoolean(bool: self.started))
        }
    }

    func register(answer: @escaping (KotlinBoolean) -> Void) {
        DispatchQueue.main.async {
            if Messaging.messaging().apnsToken != nil { return answer(KotlinBoolean(bool: true)) }
            self.registering = answer
            UIApplication.shared.registerForRemoteNotifications()
        }
    }

    /// Apple's answer, nil when it gives no token.
    func registered(_ token: Data?) {
        if let token {
            if started { Messaging.messaging().apnsToken = token } else { early = token }
        }
        registering?(KotlinBoolean(bool: token != nil))
        registering = nil
    }

    func token(answer: @escaping (String?) -> Void) {
        DispatchQueue.main.async { Messaging.messaging().token { token, _ in answer(token) } }
    }

    func deleteToken(answer: @escaping (KotlinInt?) -> Void) {
        DispatchQueue.main.async {
            // The code as it is: MessagingError leaves out the one for no address to delete, which SwiftTokens reads.
            Messaging.messaging().deleteToken { error in
                answer((error as NSError?).map { KotlinInt(int: $0.domain == MessagingErrorDomain ? Int32(truncatingIfNeeded: $0.code) : 0) })
            }
        }
    }

    // An address Firebase tells by itself, and nil once one is deleted.
    func messaging(_ messaging: Messaging, didReceiveRegistrationToken fcmToken: String?) {
        HuddleGraph_iosKt.pushToken(token: fcmToken)
    }
}
