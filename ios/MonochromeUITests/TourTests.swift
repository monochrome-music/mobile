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

    func testUpdateBanner() {
        app.launchArguments = ["-updates.checked", "0", "-updates.skipped", "none"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Update available"].waitForExistence(timeout: 20))
        shot("update_banner")
        app.buttons["Later"].tap()
        XCTAssertTrue(app.staticTexts["Update available"].waitForNonExistence(timeout: 5))
        app.buttons["gearshape"].firstMatch.tap()
        let row = label("Check for updates")
        for _ in 0..<12 where !row.isHittable { app.swipeUp() }
        shot("update_settings")
        row.tap()
        XCTAssertTrue(app.staticTexts["Update available"].waitForExistence(timeout: 20))
        shot("update_settings_found")
        for store in ["AltStore", "SideStore", "Feather"] {
            if !app.staticTexts["Update available"].exists { row.tap(); _ = app.staticTexts["Update available"].waitForExistence(timeout: 20) }
            app.buttons["Update"].firstMatch.tap()
            let choice = app.buttons[store].firstMatch
            guard choice.waitForExistence(timeout: 5) else { continue }
            shot("update_menu", wait: 0.6)
            choice.tap()
            let ask = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"]
            if ask.waitForExistence(timeout: 3) { ask.tap() }
            let other = XCUIApplication(bundleIdentifier: "test.fake.\(store.lowercased())")
            let got = other.staticTexts["got"]
            XCTAssertTrue(got.waitForExistence(timeout: 10), store)
            print("LINK", store, got.label)
            app.activate()
        }
    }

    func testUpdateShare() {
        app.launchArguments = ["-updates.checked", "0", "-updates.skipped", "none"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Update available"].waitForExistence(timeout: 20))
        let share = app.buttons["Download and share"].firstMatch
        let cancel = app.buttons["Cancel"].firstMatch
        app.buttons["Update"].firstMatch.tap()
        XCTAssertTrue(share.waitForExistence(timeout: 5))
        shot("update_share_menu", wait: 0.6)
        share.tap()
        XCTAssertTrue(cancel.waitForExistence(timeout: 5))
        shot("update_share_progress", wait: 0.3)
        cancel.tap()
        XCTAssertTrue(app.buttons["Update"].firstMatch.waitForExistence(timeout: 5))
        app.buttons["Update"].firstMatch.tap()
        XCTAssertTrue(share.waitForExistence(timeout: 5))
        share.tap()
        let sheet = app.otherElements["ActivityListView"].firstMatch
        XCTAssertTrue(sheet.waitForExistence(timeout: 120))
        shot("update_share_sheet", wait: 2)
    }

    func testLikedTools() {
        app.launch()
        app.buttons["Library"].firstMatch.tap()
        let export = app.buttons["Export playlist"].firstMatch
        XCTAssertTrue(export.waitForExistence(timeout: 10))
        shot("liked_tools")
        export.tap()
        let csv = app.buttons["Export as CSV"].firstMatch
        XCTAssertTrue(csv.waitForExistence(timeout: 5))
        shot("liked_export_menu", wait: 0.6)
        csv.tap()
        XCTAssertTrue(app.otherElements["ActivityListView"].firstMatch.waitForExistence(timeout: 45))
        shot("liked_export_sheet", wait: 2)
        app.terminate()
        app.launch()
        app.buttons["Library"].firstMatch.tap()
        app.buttons["Start radio"].firstMatch.tap()
        XCTAssertTrue(label("Started radio based on playlist").waitForExistence(timeout: 5))
        shot("liked_radio", wait: 0.3)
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

    func testPlaylistLink() {
        app.launch()
        app.buttons["Library"].firstMatch.tap()
        app.buttons["Playlists and Mixes"].firstMatch.tap()
        app.buttons["New smart playlist"].firstMatch.swipeLeft()
        app.buttons["Import playlist"].firstMatch.tap()
        let field = app.textFields["Paste a playlist link"].firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        shot("link_form")
        field.tap()
        field.typeText("https://example.com/nope")
        app.buttons["Import"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["That isn't a playlist link we can read."].waitForExistence(timeout: 15))
        shot("link_invalid")
        field.tap()
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 40))
        field.typeText("https://tidal.com/browse/playlist/664afeaa-e4e8-4cb9-af3e-f3511bc0a2a9")
        app.buttons["Import"].firstMatch.tap()
        shot("link_reading", wait: 0.4)
        shot("link_matching", wait: 2.5)
        let ok = app.buttons["OK"].firstMatch
        if ok.waitForExistence(timeout: 60) {
            shot("link_missing")
            for _ in 0..<8 where !ok.isHittable { app.swipeUp() }
            ok.tap()
        }
        XCTAssertTrue(app.staticTexts["Most Listened"].firstMatch.waitForExistence(timeout: 10))
        shot("link_playlist", wait: 3)
        let more = app.buttons["More options"].firstMatch
        more.tap()
        shot("link_menu")
        app.buttons["Check for new songs"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["No new songs"].waitForExistence(timeout: 30))
        shot("link_checked", wait: 0.3)
        more.tap()
        app.buttons["Stop adding new songs"].firstMatch.tap()
        shot("link_stopped")
        more.tap()
        XCTAssertFalse(app.buttons["Stop adding new songs"].waitForExistence(timeout: 2))
    }

    func testSharedPlaylist() throws {
        let env = ProcessInfo.processInfo.environment
        guard let code = env["JOIN_CODE"], let email = env["JOIN_EMAIL"], let password = env["JOIN_PASSWORD"] else { throw XCTSkip("Needs a local account server") }
        app.launch()
        app.open(URL(string: "monochrome://join/\(code)")!)
        if app.buttons["Sign in to join"].waitForExistence(timeout: 10) {
            shot("shared_1_signed_out")
            app.buttons["Sign in to join"].tap()
            let mail = app.textFields["Email"].firstMatch
            XCTAssertTrue(mail.waitForExistence(timeout: 8))
            mail.tap()
            mail.typeText(email)
            app.secureTextFields.firstMatch.tap()
            app.secureTextFields.firstMatch.typeText(password + "\n")
            let later = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Not Now"]
            if later.waitForExistence(timeout: 6) { later.tap() }
        }
        XCTAssertTrue(app.buttons["Join playlist"].waitForExistence(timeout: 15))
        shot("shared_2_invite")
        app.buttons["Join playlist"].tap()
        XCTAssertTrue(app.buttons["People"].waitForExistence(timeout: 12))
        shot("shared_3_joined", wait: 3)
        shot("shared_4_live", wait: 8)
        dump("shared_playlist")
        app.buttons.matching(identifier: "Remove from playlist").element(boundBy: 1).tap()
        shot("shared_4b_removed", wait: 3)
        app.buttons["Reorder"].firstMatch.tap()
        shot("shared_4c_reorder")
        let from = app.staticTexts["Song 4"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.5))
        let to = app.staticTexts["Song 1"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: -0.5))
        let edge = CGVector(dx: app.frame.width - 132, dy: 0)
        from.withOffset(edge).press(forDuration: 0.3, thenDragTo: to.withOffset(edge), withVelocity: .slow, thenHoldForDuration: 0.4)
        shot("shared_4d_moved", wait: 3)
        app.buttons["Done"].firstMatch.tap()
        app.buttons["People"].tap()
        XCTAssertTrue(app.buttons["Leave playlist"].waitForExistence(timeout: 5))
        shot("shared_5_people")
        app.buttons["Leave playlist"].firstMatch.tap()
        XCTAssertTrue(app.alerts.buttons["Leave"].waitForExistence(timeout: 5))
        shot("shared_6_leave")
        app.alerts.buttons["Leave"].tap()
        shot("shared_7_left", wait: 3)
        app.buttons["Library"].firstMatch.tap()
        app.buttons["Playlists and Mixes"].firstMatch.tap()
        XCTAssertFalse(label("Road trip").exists)
        app.buttons["New playlist"].firstMatch.tap()
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("Phone mix")
        app.buttons["Create"].firstMatch.tap()
        if !app.buttons["Collaborate"].waitForExistence(timeout: 5) { label("Phone mix").tap() }
        XCTAssertTrue(app.buttons["Collaborate"].waitForExistence(timeout: 5))
        shot("shared_8_own")
        app.buttons["Collaborate"].tap()
        shot("shared_9_intro", wait: 2)
        app.buttons["Create invite link"].tap()
        XCTAssertTrue(app.buttons["Reset link"].waitForExistence(timeout: 10))
        shot("shared_10_link")
        app.buttons["Reset link"].tap()
        shot("shared_11_reset", wait: 2)
        app.buttons["Turn off"].tap()
        XCTAssertTrue(app.buttons["Turn on invite link"].waitForExistence(timeout: 8))
        shot("shared_12_off")
        app.buttons["Turn on invite link"].tap()
        XCTAssertTrue(app.buttons["Reset link"].waitForExistence(timeout: 8))
        dump("shared_link")
        app.swipeDown(velocity: .fast)
        shot("shared_13_playlist", wait: 2)
        search("daft punk")
        app.staticTexts["One More Time"].firstMatch.press(forDuration: 1)
        shot("shared_14_menu")
        dump("shared_menu")
        app.buttons["Add to playlist"].firstMatch.tap()
        XCTAssertTrue(label("Phone mix").waitForExistence(timeout: 5))
        label("Phone mix").tap()
        shot("shared_15_added", wait: 3)
    }
}
