import XCTest

// I2c-b: Huddle starts as KJB launches, Firebase only once it has a friend (none here, nor its config), so its folder in
// Application Support is made, and nothing of KJB's is in Documents, which the Files app shows (I4d), but the file that says what it's for (U4m). On the simulator this runner can read the app's files, in the container beside its own.
final class HuddleStartTest: XCTestCase {
    func testTheLaunchStartsHuddleWithoutFirebase() {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 30))
        let containers = URL(fileURLWithPath: NSHomeDirectory()).deletingLastPathComponent()
        let names = (try? FileManager.default.contentsOfDirectory(atPath: containers.path)) ?? []
        let kjb = names.map { containers.appendingPathComponent($0) }.first { container in
            let metadata = NSDictionary(contentsOf: container.appendingPathComponent(".com.apple.mobile_container_manager.metadata.plist"))
            return metadata?["MCMMetadataIdentifier"] as? String == "app.lyrify.kjb"
        }
        guard let kjb else { return XCTFail("no KJB container among \(names.count) in \(containers.path)") }
        let huddle = kjb.appendingPathComponent("Library/Application Support/KJB/huddle").path
        let made = expectation(for: NSPredicate { _, _ in FileManager.default.fileExists(atPath: huddle) }, evaluatedWith: nil)
        wait(for: [made], timeout: 30)
        // The launch makes the library too, which says in its folder what it's for.
        let songs = kjb.appendingPathComponent("Documents").path
        let told = expectation(for: NSPredicate { _, _ in FileManager.default.fileExists(atPath: songs + "/Put your songs here.txt") }, evaluatedWith: nil)
        wait(for: [told], timeout: 30)
        XCTAssertEqual(try? FileManager.default.contentsOfDirectory(atPath: songs), ["Put your songs here.txt"])
    }
}
