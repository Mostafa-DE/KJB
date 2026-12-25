import XCTest

// U3h h-5: the screens read the process's own player, extras and books (IosUiGraph), which no Kotlin test can make, as
// the player asks UIApplication. Each test puts KJB's files in a folder of its own before the launch (LaunchTest's), and
// looks for them on the screen. On the simulator this runner reaches the app's files, in the container beside its own.
final class PlayerStartTest: XCTestCase {
    private let song = "kjb-docs:/Harbour Glass.wav"
    private let folder = UUID().uuidString

    func testASongTappedInLibraryPlaysAndTheNowBarPausesItAndOpensThePlayer() throws {
        let app = try launched(with: [:], from: nil)
        let row = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Harbour Glass, '")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 60), "Library shows the song in KJB's folder")
        XCTAssertFalse(bar(app).exists, "nothing plays before the tap")
        row.tap()
        XCTAssertTrue(bar(app).waitForExistence(timeout: 30), "the Now bar shows the song tapped")
        let pause = app.buttons["Pause"]
        XCTAssertTrue(pause.waitForExistence(timeout: 30), "it plays")
        shoot("U3h Now bar")
        let place = try container().appendingPathComponent("playback.json")
        // The place moves only with the sound; stored while it plays and at a pause.
        let heard = expectation(for: NSPredicate { _, _ in
            guard let data = try? Data(contentsOf: place), let kept = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return false }
            return (kept["positionMs"] as? Int ?? 0) > 0
        }, evaluatedWith: nil)
        wait(for: [heard], timeout: 30)
        pause.tap()
        XCTAssertTrue(pause.waitForNonExistence(timeout: 30), "Pause stops it")
        bar(app).tap()
        XCTAssertTrue(app.buttons["Close the player"].waitForExistence(timeout: 30), "the Now bar opens the player")
        XCTAssertTrue(app.staticTexts["Harbour Glass"].waitForExistence(timeout: 30))
        shoot("U3h player")
        app.buttons["Close the player"].tap()
        XCTAssertTrue(app.buttons["bar LIBRARY"].waitForExistence(timeout: 30))
    }

    func testTheQueuesPageShowsTheQueueStoredBeforeTheLaunch() throws {
        let app = try launched(with: [:])
        let playlists = app.buttons["bar PLAYLISTS"]
        XCTAssertTrue(playlists.waitForExistence(timeout: 60))
        playlists.tap()
        let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Queues'")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 30), "Playlists has the Queues row")
        row.tap()
        XCTAssertTrue(app.descendants(matching: .any)["Playing now"].waitForExistence(timeout: 30))
        let card = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Night Ferry, ' AND label CONTAINS '1 of 1'")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 30), "the queue stored is the one playing")
        shoot("U3h Queues")
    }

    func testThePlayerShowsTheSongsOwnSpeedStoredBeforeTheLaunch() throws {
        let app = try launched(with: ["song-state.json": #"{"schemaVersion":1,"usual":{"speed":1.0},"songs":[{"path":"\#(song)","speed":{"speed":1.25}}]}"#])
        openPlayer(app)
        XCTAssertTrue(speed("1.25×", app).waitForExistence(timeout: 30), "the extras' speed of the song")
        shoot("U3h a song's speed")
        // Apple's own button, which no Kotlin test places. Not tapped: iOS's picker is another process's, and the simulator has nothing to play on.
        // Library's own "More options" is still in the tree behind the player, so this one goes by its place: the other end of the chevron's row.
        let close = app.buttons["Close the player"]
        let chevron = close.frame
        app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: app.frame.maxX - chevron.midX, dy: chevron.midY)).tap()
        let playOn = app.buttons["Play on"]
        XCTAssertTrue(playOn.waitForExistence(timeout: 30), "the player's menu has Apple's button\n\(app.debugDescription)")
        XCTAssertGreaterThanOrEqual(playOn.frame.height, 44, "the whole tile")
        shoot("U3h the player's menu")
        XCTAssertEqual(app.state, .runningForeground, "KJB runs on with Apple's button in the menu")
        // Dragged down by a tile that isn't Apple's, till below the screen's middle, the menu goes away.
        let tile = speed("Speed", app)
        XCTAssertTrue(tile.waitForExistence(timeout: 30), "the menu's Speed\n\(app.debugDescription)")
        tile.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95)))
        XCTAssertTrue(playOn.waitForNonExistence(timeout: 30), "the menu closes")
        // The chevron can be in the tree behind the menu too: only its tap says the player is on top again.
        close.tap()
        XCTAssertTrue(close.waitForNonExistence(timeout: 30), "the player takes a tap again, and closes")
    }

    // The song has a speed of its own too: the book's wins, so 1.5 can only be the books' own.
    func testThePlayerShowsTheBooksOwnSpeedStoredBeforeTheLaunch() throws {
        let app = try launched(with: [
            "song-state.json": #"{"schemaVersion":1,"usual":{"speed":1.0},"songs":[{"path":"\#(song)","speed":{"speed":1.25}}]}"#,
            "books.json": #"{"schemaVersion":1,"books":[{"id":"\#(song)","title":"Harbour Glass","parts":["\#(song)"],"partIndex":0,"positionMs":42000,"partPath":"\#(song)","speed":{"speed":1.5},"lastPlayedAt":1}],"marks":{"songs":["\#(song)"]}}"#,
        ], from: #"{"kind":"BOOK","key":"\#(song)","name":"Harbour Glass"}"#)
        openPlayer(app)
        XCTAssertTrue(speed("1.5×", app).waitForExistence(timeout: 30), "the books' speed of the book")
        XCTAssertFalse(speed("1.25×", app).exists)
        shoot("U3h a book's speed")
    }

    func testPullsA() throws { try pulls("old", ["-KJBOldSpeed"]) }
    func testPullsB() throws { try pulls("new", []) }
    func testPullsC() throws { try pulls("new, Compose's two drag flags off", ["-KJBDragFlags"]) }

    private func pulls(_ name: String, _ words: [String]) throws {
        // On their own these tests are the simulator's first, and KJB has no container till it has run once.
        let first = XCUIApplication()
        first.launchArguments = ["-KJBHuddleOffline", UUID().uuidString]
        first.launch()
        XCTAssertTrue(first.descendants(matching: .any)["setup welcome"].waitForExistence(timeout: 120), "KJB's first start")
        first.terminate()
        let app = try launched(with: [:], words)
        // What KJB writes at each lift of a finger it reads itself (addFinger); the handle's it doesn't.
        let left = try container().deletingLastPathComponent().appendingPathComponent("pull.txt")
        openPlayer(app)
        let close = app.buttons["Close the player"]
        XCTAssertTrue(close.waitForExistence(timeout: 30))
        // The player's first tip, which lies over the menu's foot too, is gone by then.
        sleep(8)
        let chevron = close.frame
        let screen = app.frame
        let playOn = app.buttons["Play on"]
        var lines: [String] = []
        func at(_ x: CGFloat, _ y: CGFloat) -> XCUICoordinate { app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: x, dy: y)) }
        func note(_ line: String) {
            lines.append(line)
            print("PULLS \(name) | \(line)")
        }
        func lift() -> String { (try? String(contentsOf: left, encoding: .utf8)) ?? "no lift read by KJB" }
        func menu(_ what: String, _ pull: (CGPoint, CGPoint) -> Void) {
            at(screen.maxX - chevron.midX, chevron.midY).tap()
            guard playOn.waitForExistence(timeout: 20) else { return note("\(what): NO MENU") }
            sleep(1)
            let tile = speed("Speed", app).frame
            let share = speed("Share", app).frame
            try? FileManager.default.removeItem(at: left)
            // The handle, by the tiles under it: 98 points over Share.
            pull(CGPoint(x: tile.midX, y: tile.midY), CGPoint(x: screen.midX, y: share.minY - 98))
            sleep(2)
            let there = playOn.exists
            note("\(what): \(there ? "STILL OPEN, Speed at \(Int(speed("Speed", app).frame.midY)), was \(Int(tile.midY))" : "closed"); \(lift())")
            shoot("PROBE \(name) \(what)")
            if there {
                app.buttons["Close sheet"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.15)).tap()
                if !playOn.waitForNonExistence(timeout: 10) { note("\(what): a tap over the sheet did NOT close it") }
            }
            sleep(1)
        }
        func drag(_ from: CGPoint, _ by: CGFloat, _ velocity: CGFloat, hold: TimeInterval = 0) {
            at(from.x, from.y).press(forDuration: 0.1, thenDragTo: at(from.x, from.y + by), withVelocity: XCUIGestureVelocity(velocity), thenHoldForDuration: hold)
        }
        menu("Speed, as the launch test") { tile, _ in at(tile.x, tile.y).press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95))) }
        // Short of the 56 points past which Material closes at any speed over 0: only a true speed closes these two.
        menu("Speed, 50 points at 500") { tile, _ in drag(tile, 50, 500) }
        menu("handle, 50 points at 500") { _, handle in drag(handle, 50, 500) }
        menu("Speed, 120 points at 1500") { tile, _ in drag(tile, 120, 1500) }
        menu("Speed, 120 points at 500, held 0.5 s") { tile, _ in drag(tile, 120, 500, hold: 0.5) }
        menu("handle, 190 points at 500") { _, handle in drag(handle, 190, 500) }
        menu("handle, 120 points at 1500") { _, handle in drag(handle, 120, 1500) }
        menu("handle, 350 points at 500, held 0.5 s") { _, handle in drag(handle, 350, 500, hold: 0.5) }
        menu("a tap on Close sheet") { _, _ in app.buttons["Close sheet"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.15)).tap() }
        try? FileManager.default.removeItem(at: left)
        drag(CGPoint(x: screen.midX, y: screen.height * 0.3), 150, 1500)
        sleep(2)
        note("the player, 150 points at 1500: \(close.exists && close.isHittable ? "STILL OPEN" : "closed"); \(lift())")
        shoot("PROBE \(name) player")
        XCTFail("PULLS \(name)\n" + lines.joined(separator: "\n"))
    }

    /// KJB launched past Welcome over one song in its folder, with one queue of it played from [source] (none without), and [stored] in its datastore folder.
    private func launched(with stored: [String: String], from source: String? = #"{"kind":"SONGS","key":"songs","name":""}"#, _ words: [String] = []) throws -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-KJBHuddleOffline", folder] + words
        let kept = try container()
        addTeardownBlock {
            app.terminate()
            try? FileManager.default.removeItem(at: kept)
        }
        for made in ["Documents", "datastore"] { try FileManager.default.createDirectory(at: kept.appendingPathComponent(made), withIntermediateDirectories: true) }
        try silence(seconds: 61).write(to: kept.appendingPathComponent("Documents/Harbour Glass.wav"))
        if let source {
            try Data(#"{"schemaVersion":1,"current":"q1","recent":[],"nextId":2,"nextUid":2,"queues":[{"id":"q1","source":\#(source),"name":"Night Ferry","index":0,"positionMs":42000,"updatedAt":1,"startedAt":1,"items":[{"uid":1,"path":"\#(song)"}]}]}"#.utf8).write(to: kept.appendingPathComponent("queues.json"))
        }
        for (name, text) in stored { try Data(text.utf8).write(to: kept.appendingPathComponent("datastore/" + name)) }
        app.launch()
        XCTAssertTrue(app.descendants(matching: .any)["setup welcome"].waitForExistence(timeout: 60))
        app.buttons["Get started"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["setup ready"].waitForExistence(timeout: 60))
        app.buttons["Skip tour"].tap()
        return app
    }

    private func bar(_ app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Open the player, Harbour Glass'")).firstMatch
    }

    private func openPlayer(_ app: XCUIApplication) {
        XCTAssertTrue(bar(app).waitForExistence(timeout: 60), "the Now bar shows the stored queue's song")
        bar(app).tap()
    }

    private func speed(_ text: String, _ app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", text)).firstMatch
    }

    private func shoot(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    /// This test's folder of KJB's (IosHuddleGraph.launchFolder).
    private func container() throws -> URL {
        let containers = URL(fileURLWithPath: NSHomeDirectory()).deletingLastPathComponent()
        let names = try FileManager.default.contentsOfDirectory(atPath: containers.path)
        let kjb = names.map { containers.appendingPathComponent($0) }.first { container in
            let metadata = NSDictionary(contentsOf: container.appendingPathComponent(".com.apple.mobile_container_manager.metadata.plist"))
            return metadata?["MCMMetadataIdentifier"] as? String == "app.lyrify.kjb"
        }
        return try XCTUnwrap(kjb, "no KJB container").appendingPathComponent("tmp/kjb-offline-\(folder)")
    }

    /// A WAV of silence: mono, 8 bits, 8,000 a second.
    private func silence(seconds: Int) -> Data {
        func bytes<T: FixedWidthInteger>(_ value: T) -> Data { withUnsafeBytes(of: value.littleEndian) { Data($0) } }
        let size = UInt32(seconds * 8_000)
        var wav = Data("RIFF".utf8) + bytes(size + 36) + Data("WAVEfmt ".utf8) + bytes(UInt32(16))
        wav += bytes(UInt16(1)) + bytes(UInt16(1)) + bytes(UInt32(8_000)) + bytes(UInt32(8_000)) + bytes(UInt16(1)) + bytes(UInt16(8))
        return wav + Data("data".utf8) + bytes(size) + Data(repeating: 0x80, count: Int(size))
    }
}
