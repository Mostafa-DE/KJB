import FirebaseCore
import FirebaseMessaging
import Spike
import SwiftUI
import UIKit
import UserNotifications

// Swift only where Kotlin cannot be (design.md 6.3): the app entry and the push callbacks. Everything else is the
// Kotlin framework's MainViewController.
@main
struct SpikeApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var delegate

    var body: some Scene {
        WindowGroup {
            ComposeView().ignoresSafeArea()
        }
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        AppKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

final class AppDelegate: NSObject, UIApplicationDelegate, MessagingDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        // Only the signed build carries the Firebase config (added by the sign job); the no-secret build has none.
        guard Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil else {
            Report.shared.add(check: "push", text: "no Firebase config in this build")
            return true
        }
        FirebaseApp.configure()
        Messaging.messaging().delegate = self
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { granted, _ in
            Report.shared.add(check: "push", text: "permission \(granted)")
        }
        application.registerForRemoteNotifications()
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        Messaging.messaging().apnsToken = deviceToken
        Report.shared.add(check: "push", text: "APNs registered")
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        Report.shared.add(check: "push", text: "APNs failed: \(error.localizedDescription)")
    }

    func messaging(_ messaging: Messaging, didReceiveRegistrationToken fcmToken: String?) {
        // The tester pastes the token into Firebase's test message; it goes to no report or file.
        UIPasteboard.general.string = fcmToken
        Report.shared.add(check: "push", text: fcmToken == nil ? "no FCM token" : "FCM token copied to the clipboard")
    }
}
