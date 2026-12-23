import XCTest

@MainActor
final class TourTests: XCTestCase {
    private let app = XCUIApplication()
    private var dir: URL {
        URL(fileURLWithPath: ProcessInfo.processInfo.environment["SHOT_DIR"] ?? NSTemporaryDirectory(), isDirectory: true)
    }

    private func shot(_ name: String, wait: Double = 1.2) {
        Thread.sleep(forTimeInterval: wait)
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: dir.appending(path: "ui_\(name).png"))
    }

    private func dump(_ name: String) {
        try? app.debugDescription.write(to: dir.appending(path: "ui_\(name).txt"), atomically: true, encoding: .utf8)
    }

    private func label(_ prefix: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
    }

    private func search(_ q: String) {
        app.buttons["Search"].firstMatch.tap()
        let field = app.textFields.firstMatch
        field.tap()
        field.typeText(q + "\n")
        _ = app.staticTexts["Top result"].waitForExistence(timeout: 15)
    }

    func testExplore() {
        app.launch()
        shot("home")
        app.buttons["Explore"].tap()
        shot("explore", wait: 12)
        app.buttons["Home"].firstMatch.tap()
        search("daft punk")
        shot("search_results", wait: 2)
        app.buttons["Albums"].firstMatch.tap()
        shot("search_albums", wait: 2)
        label("Discovery").tap()
        shot("album", wait: 4)
        dump("album")
        app.swipeUp()
        shot("album_scrolled")
        back()
        app.buttons["All"].firstMatch.tap()
        app.buttons["Daft Punk, Artist"].firstMatch.tap()
        shot("artist", wait: 4)
        app.swipeDown()
        shot("artist_overscroll", wait: 0.3)
        app.swipeUp()
        shot("artist_scrolled")
        dump("artist")
        back()
        app.staticTexts["One More Time"].firstMatch.tap()
        shot("playing", wait: 8)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.853)).tap()
        shot("player", wait: 3)
        dump("player")
        app.buttons["quote.bubble"].firstMatch.tap()
        shot("lyrics", wait: 5)
        app.buttons["list.bullet"].firstMatch.tap()
        shot("queue", wait: 3)
        app.buttons["list.bullet"].firstMatch.tap()
        shot("player_back", wait: 2)
        shot("player_later", wait: 20)
    }

    private func back() {
        let b = app.buttons["Back"].firstMatch
        (b.exists ? b : app.buttons["chevron.left"].firstMatch).tap()
        Thread.sleep(forTimeInterval: 0.8)
    }

    func testLibrary() {
        app.launch()
        app.buttons["Library"].firstMatch.tap()
        shot("library_liked")
        app.buttons["Albums"].firstMatch.tap()
        shot("library_albums", wait: 0.8)
        app.buttons["Artists"].firstMatch.tap()
        shot("library_artists", wait: 0.8)
        app.buttons["Playlists and Mixes"].firstMatch.tap()
        shot("library_playlists", wait: 0.8)
        app.buttons["New playlist"].firstMatch.tap()
        let name = app.textFields["Name"].firstMatch
        _ = name.waitForExistence(timeout: 3)
        name.tap()
        name.typeText("Late Night Drive")
        shot("playlist_new", wait: 0.8)
        app.buttons["Create"].firstMatch.tap()
        shot("playlist", wait: 1.2)
        back()
        app.buttons["New folder"].firstMatch.tap()
        let folder = app.textFields["Name"].firstMatch
        _ = folder.waitForExistence(timeout: 3)
        folder.tap()
        folder.typeText("Moods")
        app.buttons["Create"].firstMatch.tap()
        shot("folder_created", wait: 1.2)
        if app.buttons["chevron.left"].exists || app.buttons["Back"].exists { back() }
        shot("library_with_folder", wait: 1.2)
        label("Moods").tap()
        shot("folder", wait: 1.2)
        back()
        app.buttons["gearshape"].firstMatch.tap()
        shot("settings")
        app.swipeUp()
        shot("settings_scrolled")
        app.swipeDown()
        label("Sign in").tap()
        shot("login", wait: 1.5)
        dump("login")
    }

    func testPlay() {
        app.launch()
        search("daft punk")
        app.staticTexts["One More Time"].firstMatch.tap()
        shot("play_2s", wait: 2)
        shot("play_6s", wait: 4)
        shot("play_15s", wait: 9)
        dump("play")
        shot("play_30s", wait: 15)
    }

    func testDownloads() {
        app.launch()
        search("daft punk")
        app.buttons["Albums"].firstMatch.tap()
        Thread.sleep(forTimeInterval: 1)
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Discovery'")).allElementsBoundByIndex.last(where: \.isHittable)?.tap()
        _ = app.buttons["Download"].firstMatch.waitForExistence(timeout: 10)
        shot("dl_album", wait: 1)
        app.buttons["Download"].firstMatch.tap()
        shot("dl_album_queued", wait: 4)
        openDownloads()
        shot("dl_pending", wait: 1)
    }

    func testOffline() {
        app.launch()
        openDownloads()
        setOffline(false)
        shot("off_tab", wait: 1.5)
        setOffline(true)
        shot("off_on", wait: 1)
        app.buttons["Play"].firstMatch.tap()
        shot("off_playing", wait: 4)
        app.buttons["Home"].firstMatch.tap()
        shot("off_home", wait: 1.5)
        let tabBar = app.buttons["Home"].firstMatch.frame
        app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 120, dy: tabBar.minY - 40)).tap()
        shot("off_full", wait: 1.5)
        shot("off_next", wait: 10)
        app.swipeDown(velocity: .fast)
        Thread.sleep(forTimeInterval: 1)
        app.buttons["Library"].firstMatch.tap()
        shot("off_before_remove", wait: 1)
        app.buttons["Remove all"].firstMatch.tap()
        app.alerts.buttons["Remove all"].tap()
        shot("off_removed", wait: 1.5)
        shot("off_removed_later", wait: 8)
        setOffline(false)
        shot("off_off", wait: 1)
    }

    private func setOffline(_ on: Bool) {
        let row = app.buttons["Offline mode"].firstMatch
        if (row.value as? String == "On") != on { row.tap() }
    }

    private func openDownloads() {
        app.buttons["Library"].firstMatch.tap()
        app.buttons["Playlists and Mixes"].firstMatch.tap()
        Thread.sleep(forTimeInterval: 0.6)
        app.buttons["Downloads"].firstMatch.tap()
    }

    func testKeyboard() {
        app.launch()
        app.buttons["Search"].firstMatch.tap()
        let field = app.textFields.firstMatch
        field.tap()
        field.typeText("dua")
        shot("keyboard", wait: 2.5)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.62)).tap()
        shot("keyboard_dismissed", wait: 1)
        field.tap()
        Thread.sleep(forTimeInterval: 1.5)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.42)).tap()
        shot("keyboard_dismissed_results", wait: 1)
    }

    func testSmartPlaylist() {
        app.launch()
        app.buttons["Library"].firstMatch.tap()
        app.buttons["Playlists and Mixes"].firstMatch.tap()
        shot("smart_library")
        app.buttons["New smart playlist"].firstMatch.tap()
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("Smart test")
        shot("smart_editor", wait: 2)
        app.buttons["Add rule"].firstMatch.tap()
        shot("smart_editor_rules")
        app.buttons.matching(identifier: "Remove rule").element(boundBy: 1).tap()
        app.buttons["Create"].firstMatch.tap()
        XCTAssertTrue(app.buttons["Edit rules"].waitForExistence(timeout: 8))
        shot("smart_playlist", wait: 2)
        app.buttons["Edit rules"].firstMatch.tap()
        XCTAssertTrue(app.buttons["Save"].waitForExistence(timeout: 5))
        shot("smart_edit")
        app.buttons["Save"].firstMatch.tap()
        XCTAssertTrue(app.buttons["Edit rules"].waitForExistence(timeout: 5))
    }
}
