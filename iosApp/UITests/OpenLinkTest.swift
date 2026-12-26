import XCTest

// U2h-b: a Huddle invite link reaches the shell through KJBApp.swift, with KJB open and at a cold start. Its code is cut
// short, so the sheet that says so is the proof and nothing is sent. Offline and in a folder of its own, as LaunchTest. That
// iOS picks KJB for the link needs Apple's file on Huddle's server and a real iPhone (I6). The link names
// the test build's host (project.yml).
final class OpenLinkTest: XCTestCase {
    func testAnInviteLinkOpensItsSheetWithKJBOpenAndAtAColdStart() {
        let link = URL(string: "https://huddle.invalid/i#AQSkZ_-x")!
        let app = XCUIApplication()
        app.launchArguments = ["-KJBHuddleOffline", UUID().uuidString]
        app.launch()
        XCTAssertTrue(app.buttons["Get started"].waitForExistence(timeout: 60))
        app.buttons["Get started"].tap()
        XCTAssertTrue(app.buttons["Skip tour"].waitForExistence(timeout: 60))
        app.buttons["Skip tour"].tap()
        XCTAssertTrue(app.buttons["Library"].waitForExistence(timeout: 60))
        let sheet = app.descendants(matching: .any)["This invite link doesn't work. It may have been cut short."]
        XCTAssertFalse(sheet.exists)
        app.open(link)
        XCTAssertTrue(sheet.waitForExistence(timeout: 30), "with KJB open")
        app.terminate()
        app.open(link)
        XCTAssertTrue(sheet.waitForExistence(timeout: 60), "at a cold start")
    }
}
