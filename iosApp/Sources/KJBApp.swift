import FirebaseCore
import FirebaseMessaging
import Shared
import SwiftUI
import UIKit

// Swift only where Kotlin cannot be (lyrify-bench handoff/ios/design.md 6.3): the app entry, the links iOS opens KJB with and
// the push callbacks. The screen is :shared-ui's MainViewController.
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

final class AppDelegate: NSObject, UIApplicationDelegate, MessagingDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        // Huddle starts with KJB, Firebase or not (I2c-b), as Android's MainActivity starts it.
        HuddleGraph_iosKt.startHuddle()
        PlayerGraph_iosKt.startPlayer()
        // Only the signed build carries the Firebase config (the sign job adds it); the build job's archive has none.
        guard Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil else { return true }
        FirebaseApp.configure()
        Messaging.messaging().delegate = self
        application.registerForRemoteNotifications()
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        Messaging.messaging().apnsToken = deviceToken
    }

    // Huddle's wake-up address (I2c-b): Firebase hands a new token here, and nil once it is gone.
    func messaging(_ messaging: Messaging, didReceiveRegistrationToken fcmToken: String?) {
        HuddleGraph_iosKt.pushToken(token: fcmToken)
    }
}
