import XCTest

// I2c-c (lyrify-bench handoff/ios/i-plan.md 1.4, design I2c-D6): Huddle's debug screen, reached with -KJBHuddleDebug in a
// debug build, keeps the name typed across a relaunch.
final class HuddleDebugTest: XCTestCase {
    func testDebugScreenKeepsAName() {
        let app = XCUIApplication()
        app.launchArguments = ["-KJBHuddleDebug"]
        app.launch()
        XCTAssertTrue(app.descendants(matching: .any)["huddle-debug"].waitForExistence(timeout: 60))
        let name = app.descendants(matching: .any)["huddle-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 30))
        name.tap()
        // A run before this one (-retry-tests-on-failure) may have kept a name: it goes first.
        let typed = (name.value as? String) ?? ""
        name.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: typed.count) + "Rook")
        app.descendants(matching: .any)["huddle-save"].tap()
        let said = app.descendants(matching: .any)["huddle-said"]
        wait(for: [expectation(for: NSPredicate(format: "label == %@", "name: saved"), evaluatedWith: said)], timeout: 30)

        app.terminate()
        app.launch()
        let again = app.descendants(matching: .any)["huddle-name"]
        XCTAssertTrue(again.waitForExistence(timeout: 60))
        wait(for: [expectation(for: NSPredicate(format: "value == %@", "Rook"), evaluatedWith: again)], timeout: 30)
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "huddle-debug"
        shot.lifetime = .keepAlways
        add(shot)
    }
}
