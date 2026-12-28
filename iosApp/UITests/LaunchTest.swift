import XCTest

// T-I1-1 (lyrify-bench handoff/ios/design.md 13): the app starts and shows onboarding's Welcome from :shared-ui's
// framework, Get started reaches You're ready, and Skip tour the shell, whose bar's tabs each open (U2b), and whose
// header opens Huddle on its name step (U2h-a). Compose Multiplatform gives a testTag to iOS as the accessibility
// identifier, and a contentDescription as its label. Launched with -KJBHuddleOffline and a folder name of its own, which
// a debug build honours: Huddle sends nothing, and the settings and Huddle's files go in that folder, so the second
// launch here finds them (setup done, Rook) and the next run starts clean (U1g).
final class LaunchTest: XCTestCase {
    func testTheAppOpensOnWelcomeAndGetStartedReachesReady() {
        let app = XCUIApplication()
        app.launchArguments = ["-KJBHuddleOffline", UUID().uuidString]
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
        // By the bar's own tags: a tab's header says its name too, and Library's own tabs have a Playlists of theirs (U4b).
        let library = app.buttons["bar LIBRARY"]
        XCTAssertTrue(library.waitForExistence(timeout: 60))
        let selected = NSPredicate(format: "isSelected == true")
        let hittable = NSPredicate(format: "isHittable == true")
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: selected, object: library)], timeout: 30), .completed)
        let atShell = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        atShell.name = "U2b shell"
        atShell.lifetime = .keepAlways
        add(atShell)
        for (tag, name) in [("bar PLAYLISTS", "Playlists"), ("bar SEARCH", "Search"), ("bar TOOLS", "Tools"), ("bar LIBRARY", "Library")] {
            let tab = app.buttons[tag]
            XCTAssertTrue(tab.waitForExistence(timeout: 30), name)
            XCTAssertEqual(tab.label, name)
            tab.tap()
            // Search opens with its field ready and the keyboard in the bar's place; the keyboard's search key brings the bar back.
            if tag == "bar SEARCH" {
                let key = app.keyboards.buttons["Search"]
                XCTAssertTrue(key.waitForExistence(timeout: 30), "Search opens with the keyboard up")
                // It exists while the keyboard still slides in, where a tap goes nowhere, and under iOS's tip on sliding from key
                // to key, which lies over a new simulator's first keyboard until its Continue is tapped.
                let tip = app.otherElements["UIContinuousPathIntroductionView"].buttons["Continue"]
                let end = Date(timeIntervalSinceNow: 30)
                while !key.isHittable && Date() < end {
                    if tip.waitForExistence(timeout: 1) {
                        tip.tap()
                        _ = tip.waitForNonExistence(timeout: 5)
                    }
                }
                XCTAssertTrue(key.isHittable, "the keyboard is all the way up with nothing over it\n\(app.debugDescription)")
                key.tap()
                XCTAssertTrue(tab.waitForExistence(timeout: 30), "the bar is back once the keyboard is away")
            }
            XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: selected, object: tab)], timeout: 30), .completed, name)
        }
        // The bar holds those four only: the tabs the default leaves off, Downloads among them, are not on it.
        // Huddle is at the end of every header instead.
        let bar = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'bar '")).allElementsBoundByIndex.map { $0.identifier }
        XCTAssertEqual(bar.sorted(), ["bar LIBRARY", "bar PLAYLISTS", "bar SEARCH", "bar TOOLS"])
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
        // U2h-a council r1 C: the keyboard takes the bar's place, and Save stays above it.
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 30), "the keyboard is up")
        let gone = NSPredicate(format: "exists == false")
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: gone, object: library)], timeout: 30), .completed, "no bar over the keyboard")
        let save = app.buttons["Save"]
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: hittable, object: save)], timeout: 30), .completed, "Save can be tapped above the keyboard")
        let atName = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        atName.name = "U2h-a name step, keyboard up"
        atName.lifetime = .keepAlways
        add(atName)
        save.tap()
        XCTAssertTrue(app.descendants(matching: .any)["Your Huddle has room for friends"].waitForExistence(timeout: 30))
        XCTAssertTrue(app.descendants(matching: .any)["Invite a friend"].exists)
        XCTAssertFalse(app.descendants(matching: .any)["Start a Camp"].exists)
        let atHuddle = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        atHuddle.name = "U2h-a empty Huddle"
        atHuddle.lifetime = .keepAlways
        add(atHuddle)
        // U1g: the next launch opens on the shell, setup kept, and Huddle has Rook's name.
        app.terminate()
        app.launch()
        XCTAssertTrue(library.waitForExistence(timeout: 60), "the shell, not Welcome")
        XCTAssertFalse(app.descendants(matching: .any)["setup welcome"].exists)
        // The header says "Huddle" until it has read the name too, so the Huddle it opens is the proof: no name step.
        XCTAssertTrue(app.buttons["Huddle"].waitForExistence(timeout: 60))
        app.buttons["Huddle"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["Your Huddle has room for friends"].waitForExistence(timeout: 30), "Huddle kept Rook's name")
        let atSecond = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        atSecond.name = "U1g second launch"
        atSecond.lifetime = .keepAlways
        add(atSecond)
        // U4e: Tools > Settings > Theme > Dark. The clock follows the theme, which only the picture shows.
        app.buttons["Back"].tap()
        let tools = app.buttons["bar TOOLS"]
        XCTAssertTrue(tools.waitForExistence(timeout: 30))
        tools.tap()
        XCTAssertTrue(app.buttons["Settings"].waitForExistence(timeout: 30))
        app.buttons["Settings"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["Playback"].waitForExistence(timeout: 30))
        let theme = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Theme'")).firstMatch
        for _ in 0..<6 where !(theme.exists && theme.isHittable) { app.swipeUp() }
        tapAtRest(theme)
        let dark = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Dark'")).firstMatch
        XCTAssertTrue(dark.waitForExistence(timeout: 30))
        dark.tap()
        let chosen = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Theme' AND label CONTAINS 'Dark'")).firstMatch
        XCTAssertTrue(chosen.waitForExistence(timeout: 30), "Settings says Dark")
        let atDark = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        atDark.name = "U4e Settings, Dark"
        atDark.lifetime = .keepAlways
        add(atDark)
    }
}

extension XCTestCase {
    /// Taps [row] once two looks find it in one place: a list springing back from its end, even by its last pixel, takes the
    /// tap for itself (Compose). The row stays, so the wait for it to go keeps the looks a second apart.
    func tapAtRest(_ row: XCUIElement) {
        var place = CGRect.null
        let end = Date(timeIntervalSinceNow: 30)
        while row.frame != place && Date() < end {
            place = row.frame
            _ = row.waitForNonExistence(timeout: 1)
        }
        XCTAssertEqual(row.frame, place, "\(row.label) is at rest")
        row.tap()
    }
}
