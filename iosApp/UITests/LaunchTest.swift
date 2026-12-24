import XCTest

// T-I1-1 (lyrify-bench handoff/ios/design.md 13): the app starts and shows onboarding's Welcome from :shared-ui's
// framework, Get started reaches You're ready, and Skip tour the shell, whose bar's tabs each open (U2b), and whose
// header opens Huddle on its name step (U2h-a). Compose Multiplatform gives a testTag to iOS as the accessibility
// identifier, and a contentDescription as its label. One test, as the settings (setup done) and Huddle's name stay in
// the app's files from one test to the next.
final class LaunchTest: XCTestCase {
    func testTheAppOpensOnWelcomeAndGetStartedReachesReady() {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 30))
        let welcome = app.descendants(matching: .any)["setup welcome"]
        XCTAssertTrue(welcome.waitForExistence(timeout: 60))
        XCTAssertEqual(welcome.label, "KJB")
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
        // U2h-a: each tab's header names it too, as a title; the bar's tab is the button.
        let library = app.buttons["Library"]
        XCTAssertTrue(library.waitForExistence(timeout: 60))
        let selected = NSPredicate(format: "isSelected == true")
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: selected, object: library)], timeout: 30), .completed)
        let atShell = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        atShell.name = "U2b shell"
        atShell.lifetime = .keepAlways
        add(atShell)
        for name in ["Playlists", "Search", "Tools", "Library"] {
            let tab = app.buttons[name]
            XCTAssertTrue(tab.waitForExistence(timeout: 30), name)
            tab.tap()
            XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: selected, object: tab)], timeout: 30), .completed, name)
        }
        // The bar holds those four only: the tabs the default leaves off, Downloads among them, are not on it. Huddle is at
        // the end of every header instead.
        for name in ["Queues", "Favourites", "Downloads", "Books", "Insights"] {
            XCTAssertFalse(app.descendants(matching: .any)[name].exists, name)
        }
        // U2h-a: the header's Huddle opens on its name step; a name shows the empty Huddle, with no Camp to start.
        let unnamed = app.buttons["Huddle, not joined yet"]
        XCTAssertTrue(unnamed.waitForExistence(timeout: 60), "a fresh install's Huddle has no name")
        unnamed.tap()
        XCTAssertTrue(app.descendants(matching: .any)["Pick your name"].waitForExistence(timeout: 30))
        // Compose's text field is a text view to XCUITest, named by its label.
        let field = app.textViews["Your name"]
        XCTAssertTrue(field.waitForExistence(timeout: 30))
        field.tap()
        field.typeText("Rook")
        app.buttons["Save"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["Your Huddle has room for friends"].waitForExistence(timeout: 30))
        XCTAssertTrue(app.descendants(matching: .any)["Invite a friend"].exists)
        XCTAssertFalse(app.descendants(matching: .any)["Start a Camp"].exists)
        let atHuddle = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        atHuddle.name = "U2h-a empty Huddle"
        atHuddle.lifetime = .keepAlways
        add(atHuddle)
    }
}
