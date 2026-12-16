import XCTest

// T-I1-1 (lyrify-bench handoff/ios/design.md 13): the app starts and shows the placeholder screen from :shared-ui's
// framework. Compose Multiplatform gives a testTag to iOS as the accessibility identifier.
final class LaunchTest: XCTestCase {
    func testTheAppStartsAndShowsThePlaceholder() {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 30))
        let placeholder = app.descendants(matching: .any)["placeholder"]
        XCTAssertTrue(placeholder.waitForExistence(timeout: 60))
        XCTAssertEqual(placeholder.label, "KJB is coming to iPhone.")
    }
}
