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
        // Home keeps its own copy of the song behind this page, so take the one a finger could reach.
        let rows = app.buttons.containing(.staticText, identifier: "First Light 124").allElementsBoundByIndex
        try XCTUnwrap(rows.first { $0.isHittable }, "the song cannot be tapped").tap()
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

    /// A shared playlist, read, matched and saved.
    func testLink() throws {
        app.launch()
        app.tabBars.buttons["Library"].tap()
        app.buttons["Import From a Link"].firstMatch.tap()
        let field = app.textFields["link"].firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30))
        shot("30-link")
        field.tap()
        field.typeText("https://open.spotify.com/album/4yP0hdKOZPNshxUOjY0cZj\n")
        let bring = app.buttons["import"].firstMatch
        XCTAssertTrue(bring.waitForExistence(timeout: 60), "the list was not read")
        shot("31-link-read")
        bring.tap()
        let said = app.staticTexts["imported"].firstMatch
        wait(said, "label BEGINSWITH 'Saved'", 240)
        print("APPY import: \(said.label)")
        shot("32-link-saved")
        app.buttons["Open Playlist"].firstMatch.tap()
        sleep(3)
        shot("33-link-playlist")
    }

    /// As far as Google's own page: nobody's password belongs in a test.
    func testSignIn() throws {
        app.launch()
        app.buttons["Customise"].firstMatch.tap()
        let button = app.buttons["Sign In with Google"].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 60))
        shot("19-account")
        button.tap()
        XCTAssertTrue(app.webViews.textFields.firstMatch.waitForExistence(timeout: 300), "Google's page did not open")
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
        // A finger lands anywhere, so the page has to scroll from any kind of row.
        let top = app.buttons["Sign In with Google"].firstMatch
        for row in ["Songs Measured", "Length of a Mix", "Crossfade", "Even Loudness"] {
            let found = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", row)).firstMatch
            XCTAssertTrue(found.waitForExistence(timeout: 20), row)
            let before = top.frame.minY
            let from = found.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.5))
            from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: -110)), withVelocity: XCUIGestureVelocity(500), thenHoldForDuration: 0.3)
            sleep(1)
            let moved = top.exists ? before - top.frame.minY : 999
            print("APPY dragged from \(row): moved \(Int(moved))")
            shot("14-from-" + row.replacingOccurrences(of: " ", with: "-"))
            XCTAssertGreaterThan(moved, 40, "dragging from \(row) does not scroll")
            for _ in 0..<2 where !(top.exists && abs(top.frame.minY - before) < 3) {
                app.swipeDown(velocity: XCUIGestureVelocity(700)); sleep(1)
                if !app.buttons["Done"].exists { app.buttons["Customise"].firstMatch.tap(); sleep(2) }
            }
        }
        func show(_ element: XCUIElement, _ name: String) {
            for _ in 0..<12 where !(element.exists && element.isHittable) {
                let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.03, dy: 0.75))
                from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: -330)), withVelocity: XCUIGestureVelocity(900), thenHoldForDuration: 0.2)
            }
            XCTAssertTrue(element.exists && element.isHittable, "\(name) cannot be reached")
            shot(name)
        }
        show(app.buttons["Mono"].firstMatch, "16-icons")
        app.buttons["Gold"].firstMatch.tap()
        sleep(3)
        shot("16b-icon-changed")
        if app.alerts.firstMatch.exists { app.alerts.buttons.firstMatch.tap() }
        show(app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Website and Source'")).firstMatch, "17-foot")
        app.buttons["Done"].tap()
        app.tabBars.buttons["Library"].tap()
        app.buttons["Favourites"].firstMatch.tap()
        sleep(1)
        shot("18-favourites")
    }
}
