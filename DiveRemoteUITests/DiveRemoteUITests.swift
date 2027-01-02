import XCTest

/// Drives the real Mac through the app, so it needs a paired simulator and Calculator open on the Mac.
@MainActor
final class DiveRemoteUITests: XCTestCase {
    private let app = XCUIApplication()

    override func setUp() async throws {
        continueAfterFailure = false
        // Accepts a pairing link sent with `simctl openurl`.
        let open = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"]
        if open.waitForExistence(timeout: 2) {
            open.tap()
            let pair = app.buttons.matching(NSPredicate(format: "label IN {'Pair', 'Pair again', 'Switch'}")).firstMatch
            if pair.waitForExistence(timeout: 5) { pair.tap() }
            _ = app.tabBars.firstMatch.waitForExistence(timeout: 10)
        }
        app.launch()
    }

    private func shoot(_ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func bringCalculatorForward() {
        app.tabBars.buttons["Computer"].tap()
        let search = app.searchFields.firstMatch
        XCTAssert(search.waitForExistence(timeout: 10))
        shoot("mac")
        search.tap()
        search.typeText("Calculator")
        let open = app.buttons["Calculator"].firstMatch
        XCTAssert(open.waitForExistence(timeout: 15))
        open.tap()
        XCTAssert(app.buttons["Equals"].waitForExistence(timeout: 15))
    }

    func testTapCalculator() {
        bringCalculatorForward()
        for key in ["All Clear", "7", "Add", "8", "Equals"] {
            let button = app.buttons[key].exists ? app.buttons[key] : app.buttons["Clear"]
            XCTAssert(button.wait(for: \.isEnabled, toEqual: true, timeout: 10), key)
            button.tap()
        }
        XCTAssert(app.staticTexts.containing(NSPredicate(format: "label ENDSWITH '15'")).firstMatch.waitForExistence(timeout: 10))
        shoot("tap")
    }

    func testScreen() {
        app.tabBars.buttons["Screen"].tap()
        XCTAssert(app.descendants(matching: .any)["screen"].waitForExistence(timeout: 15))
        sleep(3)
        shoot("screen")
        app.descendants(matching: .any)["screen"].pinch(withScale: 2.5, velocity: 2)
        sleep(4)
        shoot("screen-zoomed")
    }

    /// Looks only, so it changes nothing on the Mac.
    func testTour() {
        app.tabBars.buttons["Controls"].tap()
        sleep(5)
        shoot("tap")
        app.tabBars.buttons["Computer"].tap()
        sleep(3)
        shoot("mac")
        app.tabBars.buttons["Screen"].tap()
        app.buttons["Type"].tap()
        sleep(2)
        shoot("type")
        app.buttons["Hide Keyboard"].tap()
        app.buttons["Trackpad"].tap()
        sleep(2)
        shoot("trackpad")
    }

    func testAsk() {
        app.tabBars.buttons["Ask"].tap()
        let task = app.textViews["task"].exists ? app.textViews["task"] : app.textFields["task"]
        XCTAssert(task.waitForExistence(timeout: 10))
        task.tap()
        task.typeText("In Calculator, compute 21+22 and tell me the result")
        app.buttons["Start"].tap()
        XCTAssert(app.buttons["Stop"].waitForExistence(timeout: 10))
        sleep(4)
        shoot("ask-running")
        let result = app.descendants(matching: .any)["result"].firstMatch
        XCTAssert(result.waitForExistence(timeout: 90))
        XCTAssert(result.label.contains("43"), result.label)
        shoot("ask-done")
    }

    /// Nothing here touches the Mac beyond asking it to write text.
    func testQueue() {
        app.tabBars.buttons["Ask"].tap()
        let task = app.descendants(matching: .any)["task"].firstMatch
        XCTAssert(task.waitForExistence(timeout: 10))
        task.tap()
        task.typeText("Write the numbers one to four hundred in words. Do not use any tool.")
        app.buttons["Start"].tap()
        XCTAssert(app.buttons["Stop"].waitForExistence(timeout: 10))
        task.tap()
        task.typeText("Reply with the word ready. Do not use any tool.")
        app.buttons["Queue"].tap()
        XCTAssert(app.staticTexts["Queued"].waitForExistence(timeout: 10))
        shoot("queued")
        app.buttons["Remove from Queue"].tap()
        XCTAssert(app.staticTexts["Queued"].waitForNonExistence(timeout: 10))
        app.buttons["Stop"].tap()
        XCTAssert(app.buttons["Start"].waitForExistence(timeout: 20))
        shoot("stopped")
    }

    /// Looks only. Needs a task the Mac still remembers.
    func testHistory() {
        app.tabBars.buttons["Ask"].tap()
        app.buttons["History"].tap()
        XCTAssert(app.navigationBars["History"].waitForExistence(timeout: 5))
        let task = app.cells.firstMatch
        XCTAssert(task.waitForExistence(timeout: 10))
        shoot("history")
        task.tap()
        XCTAssert(app.buttons["Run again"].waitForExistence(timeout: 5))
        shoot("history-task")
    }

    /// Moves the Mac's pointer but never clicks.
    func testTrackpad() {
        app.tabBars.buttons["Screen"].tap()
        XCTAssert(app.descendants(matching: .any)["screen"].waitForExistence(timeout: 15))
        app.buttons["Trackpad"].tap()
        let pad = app.descendants(matching: .any)["trackpad"].firstMatch
        XCTAssert(pad.waitForExistence(timeout: 5))
        XCTAssert(app.buttons["Stop Live View"].exists)
        sleep(2)
        shoot("trackpad")
        let start = pad.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.4))
        start.press(forDuration: 0.05, thenDragTo: pad.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.7)))
        sleep(2)
        shoot("trackpad-moved")
    }

    /// The Simulator may not recognize speech, so this only proves the switch is safe.
    func testHandsFree() {
        app.tabBars.buttons["Ask"].tap()
        app.buttons["Hands-Free"].tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for _ in 0..<2 {
            let yes = springboard.buttons.matching(NSPredicate(format: "label IN {'Allow', 'OK'}")).firstMatch
            if yes.waitForExistence(timeout: 4) { yes.tap() }
        }
        sleep(3)
        shoot("hands-free")
        XCTAssertEqual(app.state, .runningForeground)
    }

    /// Needs a page in front on the Mac with a "Delete everything" button, a Name field and a password field.
    func testTypeAndApprove() {
        app.tabBars.buttons["Controls"].tap()
        let delete = app.buttons["Delete everything"]
        XCTAssert(delete.waitForExistence(timeout: 15))
        XCTAssert(app.staticTexts["Password. Type this one on the computer."].exists || app.buttons["Secret"].exists)
        let before = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Deleted' OR label BEGINSWITH 'Nothing'")).firstMatch.label

        delete.tap()
        XCTAssert(app.buttons["Don't Allow"].waitForExistence(timeout: 10))
        sleep(1)
        shoot("approval")
        app.buttons["Don't Allow"].tap()
        app.buttons["Refresh"].firstMatch.tap()
        sleep(3)
        XCTAssert(app.descendants(matching: .any)[before].firstMatch.exists, "Changed after a no")

        delete.tap()
        XCTAssert(app.buttons["Allow"].waitForExistence(timeout: 10))
        app.buttons["Allow"].tap()
        XCTAssert(app.descendants(matching: .any)[before].firstMatch.waitForNonExistence(timeout: 10), "Unchanged after a yes")

        let name = app.buttons["Name"]
        XCTAssert(name.wait(for: \.isEnabled, toEqual: true, timeout: 10))
        name.tap()
        let field = app.descendants(matching: .any)["typed"].firstMatch
        XCTAssert(field.waitForExistence(timeout: 5))
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 60) + "Hello from the phone")
        shoot("typing")
        app.buttons["Send"].tap()
        XCTAssert(app.staticTexts["Hello from the phone"].waitForExistence(timeout: 1) || name.wait(for: \.value.debugText, toEqual: "Hello from the phone", timeout: 10))
        shoot("typed")

        delete.press(forDuration: 1.2)
        XCTAssert(app.buttons["Right-Click"].waitForExistence(timeout: 5))
        app.buttons["Right-Click"].tap()
        sleep(3)
        shoot("right-click")
    }
}

private extension Optional<Any> {
    var debugText: String { self as? String ?? "" }
}
