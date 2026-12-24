import XCTest

// U2h-a: Huddle opens from the end of a tab's header, on its name step the first time; a name shows the empty Huddle,
// with no Camp to start. Huddle's name stays in the app's files, so a run after the first finds Huddle with its name.
final class HuddleTabTest: XCTestCase {
    func testTheHeaderOpensHuddleOnItsNameStepAndANameShowsTheEmptyHuddle() {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 30))
        let start = app.buttons["Get started"]
        XCTAssertTrue(start.waitForExistence(timeout: 60))
        start.tap()
        let skip = app.buttons["Skip tour"]
        XCTAssertTrue(skip.waitForExistence(timeout: 60))
        skip.tap()
        let unnamed = app.descendants(matching: .any)["Huddle, not joined yet"]
        XCTAssertTrue(unnamed.waitForExistence(timeout: 60), "a fresh install's Huddle has no name")
        unnamed.tap()
        XCTAssertTrue(app.descendants(matching: .any)["Pick your name"].waitForExistence(timeout: 30))
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30))
        field.tap()
        field.typeText("Rook")
        app.buttons["Save"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["Your Huddle has room for friends"].waitForExistence(timeout: 30))
        XCTAssertTrue(app.descendants(matching: .any)["Invite a friend"].exists)
        XCTAssertFalse(app.descendants(matching: .any)["Start a Camp"].exists)
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "U2h-a empty Huddle"
        shot.lifetime = .keepAlways
        add(shot)
    }
}
