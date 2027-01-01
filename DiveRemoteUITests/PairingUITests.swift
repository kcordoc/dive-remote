import XCTest

/// Needs a simulator that isn't paired. Nothing answers at the address in the link.
@MainActor
final class PairingUITests: XCTestCase {
    private let app = XCUIApplication()

    private func shoot(_ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    func testLinkOpensTheClosedApp() throws {
        continueAfterFailure = false
        app.launch()
        try XCTSkipUnless(app.staticTexts["Pair with your computer"].waitForExistence(timeout: 5), "This simulator is paired.")
        shoot("unpaired")
        app.terminate()

        let print = String(repeating: "A", count: 43)
        app.open(URL(string: "diveremote://pair?v=2&h=Studio-Mac.local,10.255.255.1&p=47847&f=\(print)&c=test")!)
        XCTAssert(app.staticTexts["Pair with Studio-Mac?"].waitForExistence(timeout: 10))
        shoot("confirm")
        app.buttons["Pair"].tap()
        XCTAssert(app.staticTexts["Pairing with Studio-Mac"].waitForExistence(timeout: 10))
        shoot("pairing")
        XCTAssert(app.staticTexts["Not paired"].waitForExistence(timeout: 60))
        shoot("failed")
        app.buttons["Try again"].tap()
        XCTAssert(app.staticTexts["Pairing with Studio-Mac"].waitForExistence(timeout: 5))
        app.buttons["Cancel"].tap()
        XCTAssert(app.staticTexts["Pair with your computer"].waitForExistence(timeout: 5))
    }
}
