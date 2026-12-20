import XCTest

// T-I1-1 (lyrify-bench handoff/ios/design.md 13): the app starts and shows onboarding's Welcome from :shared-ui's
// framework, Get started reaches You're ready, and Skip tour the shell, whose bar's tabs each open (U2b). Compose
// Multiplatform gives a testTag to iOS as the accessibility identifier, and a contentDescription as its label.
final class LaunchTest: XCTestCase {
    func testTheAppOpensOnWelcomeAndGetStartedReachesReady() {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 30))
        let welcome = app.descendants(matching: .any)["setup welcome"]
        XCTAssertTrue(welcome.waitForExistence(timeout: 60))
        let atWelcome = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        atWelcome.name = "U1f welcome"
        atWelcome.lifetime = .keepAlways
        add(atWelcome)
        app.buttons["Get started"].tap()
        let ready = app.descendants(matching: .any)["setup ready"]
        XCTAssertTrue(ready.waitForExistence(timeout: 60))
        let atReady = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        atReady.name = "U1f ready"
        atReady.lifetime = .keepAlways
        add(atReady)
        // U2b: Skip tour reaches the shell; the bar holds the default tabs, and each tab opens.
        app.buttons["Skip tour"].tap()
        let library = app.descendants(matching: .any)["Library"]
        XCTAssertTrue(library.waitForExistence(timeout: 60))
        XCTAssertTrue(library.isSelected)
        let atShell = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        atShell.name = "U2b shell"
        atShell.lifetime = .keepAlways
        add(atShell)
        for name in ["Playlists", "Search", "Tools", "Library"] {
            let tab = app.descendants(matching: .any)[name]
            XCTAssertTrue(tab.waitForExistence(timeout: 30), name)
            tab.tap()
            XCTAssertTrue(tab.isSelected, name)
        }
        XCTAssertFalse(app.descendants(matching: .any)["Downloads"].exists)
    }
}
