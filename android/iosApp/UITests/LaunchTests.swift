import XCTest

/// Smoke test on the simulator: the app starts (a crash at launch builds fine, see the NSLog crash of the first
/// device build), Home shows, and picking a stop from the search returns to Home without the keyboard.
final class LaunchTests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
    }

    func testHomeShowsAfterLaunch() {
        XCTAssertTrue(app.navigationBars["postauto"].waitForExistence(timeout: 20), "Home did not appear")
        XCTAssertTrue(app.buttons["station-from"].exists)
    }

    /// Search, pick, back on Home with no keyboard. The device bug this guards against (search controller left
    /// active, keyboard back on a later Home update) does not reproduce on the simulator: the test passes without
    /// the fix too. It checks the round trip, not that fix.
    func testPickFromSearchLeavesNoKeyboard() throws {
        XCTAssertTrue(app.buttons["station-from"].waitForExistence(timeout: 20))
        app.buttons["station-from"].tap()

        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5), "stop picker has no search field")
        field.tap()
        field.typeText("Bozen")
        guard app.keyboards.firstMatch.waitForExistence(timeout: 3) else {
            throw XCTSkip("no software keyboard (simulator uses the hardware keyboard): nothing to check")
        }

        let result = app.buttons.matching(identifier: "station-row").firstMatch
        guard result.waitForExistence(timeout: 15) else {
            throw XCTSkip("no stop index yet (search found nothing)")
        }
        result.tap()

        XCTAssertTrue(app.navigationBars["postauto"].waitForExistence(timeout: 5), "picking did not return to Home")
        // Give a later Home update (e.g. departures loading) the chance to bring the keyboard back.
        let keyboard = app.keyboards.firstMatch
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: keyboard)
        XCTAssertEqual(XCTWaiter().wait(for: [gone], timeout: 3), .completed, "keyboard still up after leaving the picker")
        Thread.sleep(forTimeInterval: 3)
        XCTAssertFalse(keyboard.exists, "keyboard came back on Home")
    }
}
