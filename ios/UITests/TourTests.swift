import XCTest

/// Uses the app the way a listener would, and keeps a picture of every screen.
final class TourTests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = true
        app = XCUIApplication()
        app.launchEnvironment["APPY_SEED"] = ProcessInfo.processInfo.environment["APPY_SEED"] ?? "/tmp/appy-songs"
    }

    private func shot(_ name: String) {
        let picture = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        picture.name = name
        picture.lifetime = .keepAlways
        add(picture)
    }
    private func seconds(_ text: String) -> Int { text.split(separator: ":").compactMap { Int($0) }.reduce(0) { $0 * 60 + $1 } }

    private func openPlayer() {
        let mini = app.buttons["mini"]
        XCTAssertTrue(mini.waitForExistence(timeout: 60))
        mini.tap()
        XCTAssertTrue(app.staticTexts["elapsed"].waitForExistence(timeout: 30))
    }
    private func wait(_ element: XCUIElement, _ rule: String, _ seconds: Double) {
        wait(for: [expectation(for: NSPredicate(format: rule), evaluatedWith: element)], timeout: seconds)
    }

    /// Two songs from this iPhone, and the mix between them.
    func testMix() throws {
        app.launchEnvironment["APPY_MEASURE"] = "1"
        app.launch()
        XCTAssertTrue(app.staticTexts["First Light 124"].firstMatch.waitForExistence(timeout: 90), "the songs were not added")
        shot("01-home")
        app.buttons["Customise"].firstMatch.tap()
        let count = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Songs Measured' AND (label CONTAINS '2' OR value CONTAINS '2')")).firstMatch
        XCTAssertTrue(count.waitForExistence(timeout: 600), "the songs were not measured")
        app.buttons["Done"].tap()
        app.tabBars.buttons["Library"].tap()
        sleep(1)
        shot("02-library")
        app.buttons.containing(.staticText, identifier: "First Light 124").firstMatch.tap()
        openPlayer()
        let elapsed = app.staticTexts["elapsed"], title = app.staticTexts["title"]
        let before = seconds(elapsed.label)
        sleep(6)
        XCTAssertGreaterThanOrEqual(seconds(elapsed.label) - before, 3, "the song is not moving")
        shot("03-now-playing")
        app.otherElements["scrubber"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.66, dy: 0.5)).tap()
        // Pictures only: asking the screen for its words can take longer than the mix does on a slow Mac.
        for i in 0..<16 { usleep(1_200_000); shot("05-mix-\(i)") }
        wait(title, "label CONTAINS 'Second Sun'", 120)
        shot("06-after-mix")
    }

    /// YouTube Music and the Internet Archive, up to hearing a FLAC and reading along.
    func testWeb() throws {
        app.launch()
        app.tabBars.buttons["Search"].tap()
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30))
        field.tap()
        field.typeText("jack johnson banana pancakes\n")
        XCTAssertTrue(app.staticTexts["Banana Pancakes"].firstMatch.waitForExistence(timeout: 60), "YouTube Music found nothing")
        sleep(8)
        shot("08-youtube-music")
        app.segmentedControls.buttons["Lossless"].tap()
        sleep(12)
        let live = app.buttons.containing(.staticText, identifier: "Banana Pancakes").firstMatch
        XCTAssertTrue(live.waitForExistence(timeout: 60), "the Internet Archive found nothing")
        shot("09-lossless")
        live.tap()
        openPlayer()
        wait(app.staticTexts["elapsed"], "label != '0:00'", 240)
        sleep(6)
        shot("10-flac")
        app.buttons["Queue"].tap()
        sleep(2)
        shot("04-queue")
        app.buttons["Lyrics"].tap()
        sleep(12)
        app.otherElements["scrubber"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.5)).tap()
        sleep(4)
        shot("11-lyrics")
    }

    /// As far as Google's own page: nobody's password belongs in a test.
    func testSignIn() throws {
        app.launch()
        app.buttons["Customise"].firstMatch.tap()
        let button = app.buttons["Sign In with Google"].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 60))
        shot("19-account")
        button.tap()
        XCTAssertTrue(app.webViews.textFields.firstMatch.waitForExistence(timeout: 120), "Google's page did not open")
        XCTAssertTrue(app.staticTexts["accounts.google.com"].firstMatch.exists)
        for i in 0..<4 { sleep(8); shot("20-google-\(i)") }
        // The page has to answer, not only exist: focus the field and see the keyboard come up.
        app.webViews.textFields.firstMatch.tap()
        sleep(5)
        shot("21-google-typing")
        print("APPY sign-in page: \(app.webViews.staticTexts.allElementsBoundByIndex.prefix(8).map(\.label))")
    }

    func testCustomise() throws {
        app.launch()
        XCTAssertTrue(app.staticTexts["First Light 124"].firstMatch.waitForExistence(timeout: 90))
        app.buttons["Customise"].firstMatch.tap()
        XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 20))
        shot("13-customise")
        for (i, name) in ["14-sound", "15-look", "16-icons", "17-sources"].enumerated() {
            app.swipeUp()
            sleep(1)
            shot(name)
            if i == 2, app.buttons["Gold"].firstMatch.isHittable { app.buttons["Gold"].firstMatch.tap(); sleep(2); shot("16b-icon-changed"); if app.alerts.firstMatch.exists { app.alerts.buttons.firstMatch.tap() } }
        }
        app.buttons["Done"].tap()
        app.tabBars.buttons["Library"].tap()
        app.buttons["Favourites"].firstMatch.tap()
        sleep(1)
        shot("18-favourites")
    }
}
