import XCTest

/// Uses the app the way a listener would, and keeps a picture of every screen.
final class TourTests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = true
        app = XCUIApplication()
        app.launchEnvironment["APPY_SEED"] = ProcessInfo.processInfo.environment["APPY_SEED"] ?? "/tmp/appy-songs"
        app.launch()
    }

    private func shot(_ name: String) {
        let picture = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        picture.name = name
        picture.lifetime = .keepAlways
        add(picture)
    }
    private func seconds(_ text: String) -> Int { text.split(separator: ":").compactMap { Int($0) }.reduce(0) { $0 * 60 + $1 } }

    func testTour() throws {
        XCTAssertTrue(app.staticTexts["First Light 124"].firstMatch.waitForExistence(timeout: 40), "the songs were not added")
        shot("01-home")

        // A song from this iPhone.
        app.tabBars.buttons["Library"].tap()
        sleep(1)
        shot("02-library")
        app.buttons.containing(.staticText, identifier: "First Light 124").firstMatch.tap()
        let mini = app.buttons["mini"]
        XCTAssertTrue(mini.waitForExistence(timeout: 10))
        mini.tap()
        let elapsed = app.staticTexts["elapsed"]
        XCTAssertTrue(elapsed.waitForExistence(timeout: 5))
        let before = seconds(elapsed.label)
        sleep(5)
        XCTAssertGreaterThanOrEqual(seconds(elapsed.label) - before, 3, "the song is not moving")
        shot("03-now-playing")
        app.buttons["Queue"].tap()
        sleep(1)
        shot("04-queue")
        app.buttons["Queue"].tap()

        // Into the mix: near the end of a song, the next one takes over.
        sleep(12)
        app.otherElements["scrubber"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.76, dy: 0.5)).tap()
        let status = app.staticTexts["status"]
        let mixing = expectation(for: NSPredicate(format: "label BEGINSWITH 'Mixing'"), evaluatedWith: status)
        wait(for: [mixing], timeout: 45)
        shot("05-mix")
        sleep(3)
        shot("06-mix-later")
        let title = app.staticTexts["title"]
        wait(for: [expectation(for: NSPredicate(format: "label CONTAINS 'Second Sun'"), evaluatedWith: title)], timeout: 30)
        shot("07-after-mix")
        app.buttons["Pause"].firstMatch.tap()
        app.buttons["close"].firstMatch.tap()
        sleep(1)

        // Free lossless from the web, and its lyrics.
        app.tabBars.buttons["Search"].tap()
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("jack johnson banana pancakes\n")
        let youtube = app.staticTexts["Jack Johnson"].firstMatch
        _ = youtube.waitForExistence(timeout: 20)
        sleep(2)
        shot("08-youtube-music")
        app.segmentedControls.buttons["Lossless"].tap()
        let live = app.buttons.containing(.staticText, identifier: "Banana Pancakes").firstMatch
        sleep(4)
        XCTAssertTrue(live.waitForExistence(timeout: 30))
        shot("09-lossless")
        live.tap()
        sleep(2)
        mini.tap()
        wait(for: [expectation(for: NSPredicate(format: "label CONTAINS 'FLAC' OR label BEGINSWITH 'Listening'"), evaluatedWith: status)], timeout: 120)
        sleep(6)
        shot("10-flac")
        app.buttons["Lyrics"].tap()
        sleep(9)
        app.otherElements["scrubber"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.5)).tap()
        sleep(3)
        shot("11-lyrics")
        app.buttons["close"].firstMatch.tap()
        sleep(1)

        // Customise.
        app.tabBars.buttons["Home"].tap()
        sleep(1)
        shot("12-home-later")
        app.buttons["Customise"].tap()
        sleep(1)
        shot("13-customise")
        app.swipeUp()
        sleep(1)
        shot("14-customise-look")
        app.swipeUp()
        sleep(1)
        shot("15-icons")
    }
}
