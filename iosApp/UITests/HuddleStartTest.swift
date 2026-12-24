import XCTest

// I2c-b: Huddle starts as KJB launches, Firebase or not (this build has no GoogleService-Info.plist), so its folder in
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
        let documents = try? FileManager.default.contentsOfDirectory(atPath: kjb.appendingPathComponent("Documents").path)
        XCTAssertEqual(documents?.filter { $0 != "Put your songs here.txt" }, [])
    }
}
