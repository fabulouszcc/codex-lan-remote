import XCTest
import Foundation

final class LoopbackSmoke: XCTestCase {
    // Do not default to XCUIApplication(): its target in a normal Debug build
    // could already hold credentials. Only the isolated Smoke bundle may run.
    private struct Fixture: Decodable {
        let address: String
        let code: String
        let fingerprint: String
        let networkMode: String
        let expiresAt: String
    }

    private func invite() throws -> (bundleID: String, json: String) {
        let metadata = Bundle(for: Self.self).infoDictionary
        guard metadata?["SmokeMode"] as? String == "Smoke",
              let run = metadata?["SmokeRun"] as? String,
              run.wholeMatch(of: #/[a-zA-Z0-9]{6}/#) != nil,
              let folder = metadata?["FixtureBase"] as? String
        else { throw XCTSkip("Use ios/Tests/smoke.sh with a fresh loopback fixture.") }

        let base = URL(fileURLWithPath: folder).standardizedFileURL
        let url = base.appending(path: "codex-lan-mobile-test-\(run)/pair.local.json")
        guard base.lastPathComponent == ".local", url.resolvingSymlinksInPath().path == url.path,
              let bytes = try? Data(contentsOf: url), bytes.count <= 1024,
              let qr = try? JSONDecoder().decode(Fixture.self, from: bytes),
              let endpoint = qr.address.wholeMatch(of: #/https:\/\/127\.0\.0\.1:([0-9]{1,5})/#),
              let port = Int(endpoint.1), (1024...65535).contains(port),
              qr.networkMode == "lan", qr.code.wholeMatch(of: #/[0-9a-f]{32}/#) != nil,
              qr.fingerprint.wholeMatch(of: #/[0-9a-f]{64}/#) != nil,
              let raw = String(data: bytes, encoding: .utf8)
        else { throw FixtureError.invalidLoopbackFixture }
        return ("dev.codexlan.remote.ios.smoke." + run, raw.trimmingCharacters(in: .whitespacesAndNewlines))
    }

    private enum FixtureError: Error { case invalidLoopbackFixture, missingControl }

    @MainActor
    private func capture(_ app: XCUIApplication, _ label: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = label
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    @MainActor
    private func requireControl(_ element: XCUIElement, timeout: TimeInterval = 12) throws -> XCUIElement {
        guard element.waitForExistence(timeout: timeout) else {
            XCTFail("Missing simulator control: " + element.debugDescription)
            throw FixtureError.missingControl
        }
        return element
    }

    // Triggered only by the explicit --et test mode using the disposable
    // loopback peer. Reject real QR payloads even in a simulator test.
    @MainActor
    func testLocalOverlay() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let fixture = try invite()
        let metadata = Bundle(for: Self.self).infoDictionary
        guard let folder = metadata?["FixtureBase"] as? String, let run = metadata?["SmokeRun"] as? String else {
            throw FixtureError.invalidLoopbackFixture
        }
        let url = URL(fileURLWithPath: folder).standardizedFileURL
            .appending(path: "codex-lan-mobile-test-\(run)/et.local.json")
        let base = try JSONDecoder().decode(Fixture.self, from: Data(fixture.json.utf8))
        struct TestPeer: Decodable {
            struct Network: Decodable {
                let peers, name, secret, networkCidr: String
                let dhcp: Bool
            }
            let easytier: Network
        }
        guard url.resolvingSymlinksInPath().path == url.path,
              let data = try? Data(contentsOf: url), data.count < 1024,
              let qr = try? JSONDecoder().decode(Fixture.self, from: data),
              let net = try? JSONDecoder().decode(TestPeer.self, from: data).easytier,
              qr.fingerprint == base.fingerprint, qr.code == base.code, qr.expiresAt == base.expiresAt,
              qr.address == base.address.replacingOccurrences(of: "127.0.0.1", with: "10.231.94.1"),
              qr.networkMode == "easytier", net.dhcp, net.networkCidr == "10.231.94.1/24",
              net.name.wholeMatch(of: #/codex-test-[0-9a-f]{10}/#) != nil,
              net.secret.wholeMatch(of: #/[0-9a-f]{40}/#) != nil,
              net.peers.wholeMatch(of: #/tcp:\/\/127\.0\.0\.1:[1-9][0-9]{3,4}/#) != nil
        else { throw FixtureError.invalidLoopbackFixture }
        let app = XCUIApplication(bundleIdentifier: fixture.bundleID)
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }
        try requireControl(app.buttons["添加电脑"]).tap()
        let field = try requireControl(app.secureTextFields.firstMatch)
        field.tap()
        field.typeText(String(decoding: data, as: UTF8.self))
        try requireControl(app.buttons["读取配对信息"]).tap()
        let choice = try requireControl(app.switches["导入组网并使用内置 ET"].firstMatch)
        choice.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        try requireControl(app.buttons["确认配对"]).tap()
        let row = app.descendants(matching: .any).matching(identifier: "chat.mobile-test").firstMatch
        _ = try requireControl(row, timeout: 50)
        app.terminate()
        app.launch()
        try requireControl(row, timeout: 50).tap()
        _ = try requireControl(app.buttons["填入"], timeout: 25)
        capture(app, "12-overlay")
        #else
        throw XCTSkip("Simulator only")
        #endif
    }

    @MainActor
    func testPairHistoryScrollAndSend() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let fixture = try invite()
        let app = XCUIApplication(bundleIdentifier: fixture.bundleID)
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        try requireControl(app.buttons["添加电脑"]).tap()
        let field = try requireControl(app.secureTextFields.firstMatch)
        capture(app, "00-pair")
        field.tap()
        // The simulator's secure field redacts keystrokes. No shared pasteboard.
        field.typeText(fixture.json)
        try requireControl(app.buttons["读取配对信息"]).tap()
        try requireControl(app.buttons["确认配对"]).tap()

        let history = app.descendants(matching: .any).matching(identifier: "chat.history-only").firstMatch
        _ = try requireControl(history)
        capture(app, "00-directory")
        let folder = try requireControl(app.buttons["folder.example"])
        folder.tap()
        XCTAssertTrue(history.waitForNonExistence(timeout: 5))
        folder.tap()
        try requireControl(history).tap()
        XCTAssertTrue(app.staticTexts["仅查看历史"].waitForExistence(timeout: 12))
        XCTAssertTrue(app.staticTexts["已归档。"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["填入"].exists)
        let send = app.buttons["composer.send"]
        XCTAssertFalse(try requireControl(send).isEnabled)
        capture(app, "01-history")
        try requireControl(app.navigationBars.buttons.firstMatch).tap()

        try requireControl(app.descendants(matching: .any).matching(identifier: "chat.mobile-test").firstMatch).tap()
        XCTAssertTrue(app.staticTexts["桌面已就绪"].waitForExistence(timeout: 12))
        let fill = try requireControl(app.buttons["填入"])
        let model = try requireControl(app.buttons["composer.model"])
        XCTAssertTrue(model.label.contains("GPT-5.4"))
        let viewport = try requireControl(app.scrollViews.matching(identifier: "composer.recommendation").firstMatch)
        let originalPosition = fill.frame
        capture(app, "02-suggestion")
        let before = viewport.screenshot().pngRepresentation
        let start = viewport.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.9))
        let end = viewport.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1))
        start.press(forDuration: 0.05, thenDragTo: end)
        // XCUITest waits for scroll animations to settle when requesting a screenshot.
        XCTAssertTrue(viewport.screenshot().pngRepresentation != before, "Recommendation must actually scroll")
        XCTAssertEqual(fill.frame.minY, originalPosition.minY, accuracy: 2)
        XCTAssertEqual(fill.frame.minX, originalPosition.minX, accuracy: 2)
        XCTAssertFalse(app.keyboards.firstMatch.exists)
        XCTAssertTrue(fill.isHittable)
        capture(app, "03-scrolled")
        let picker = app.buttons["model.choose"]
        let rail = app.descendants(matching: .any).matching(identifier: "model.effort").firstMatch
        func closeModels() {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.08, dy: 0.22)).tap()
            XCTAssertTrue(picker.waitForNonExistence(timeout: 5))
        }
        model.tap()
        _ = try requireControl(picker)
        _ = try requireControl(rail)
        XCTAssertTrue(picker.label.contains("高"))
        XCTAssertLessThanOrEqual(rail.frame.maxY, model.frame.minY)
        capture(app, "05-model")
        picker.tap()
        let mini = try requireControl(app.buttons["model.gpt-5.4-mini"])
        XCTAssertTrue(try requireControl(app.buttons["model.gpt-5.4"]).isSelected)
        capture(app, "05-model-list")
        mini.tap()
        XCTAssertTrue(try requireControl(picker).label.contains("mini"))
        XCTAssertTrue(picker.label.contains("高"))
        _ = try requireControl(rail)
        let high = rail.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5))
        let low = rail.coordinate(withNormalizedOffset: CGVector(dx: 0.08, dy: 0.5))
        high.press(forDuration: 0.08, thenDragTo: low)
        XCTAssertTrue(try requireControl(picker).label.contains("轻度"))
        capture(app, "05-model-effort")
        closeModels()
        XCTAssertTrue(try requireControl(model).label.contains("mini"))
        XCTAssertTrue(model.label.contains("轻度"))
        fill.tap()
        XCTAssertTrue(fill.waitForNonExistence(timeout: 5))
        XCTAssertTrue(try requireControl(send).isEnabled)
        capture(app, "03-filled")
        send.tap()
        XCTAssertTrue(app.staticTexts["桌面已接收"].waitForExistence(timeout: 12))
        XCTAssertTrue(app.staticTexts["OK"].waitForExistence(timeout: 12))
        XCTAssertFalse(fill.exists)
        XCTAssertFalse(send.isEnabled)
        XCTAssertTrue(try requireControl(model).label.contains("mini"))
        XCTAssertTrue(model.label.contains("轻度"))
        capture(app, "04-receipt")

        // In-memory chat state is discarded. Restore the simulator's own
        // pairing from the keychain and fetch the last turn again.
        app.terminate()
        app.launch()
        try requireControl(app.descendants(matching: .any).matching(identifier: "chat.mobile-test").firstMatch).tap()
        XCTAssertTrue(app.staticTexts["OK"].waitForExistence(timeout: 12))
        XCTAssertFalse(fill.exists)
        XCUIDevice.shared.press(.home)
        app.activate()
        XCTAssertTrue(app.staticTexts["桌面已就绪"].waitForExistence(timeout: 12))
        XCTAssertEqual(app.staticTexts.matching(identifier: "OK").count, 1)
        XCTAssertFalse(try requireControl(send).isEnabled)
        XCTAssertTrue(try requireControl(model).label.contains("mini"))

        func back() throws {
            try requireControl(app.navigationBars.buttons.firstMatch).tap()
        }
        func openChat(_ id: String) throws {
            try requireControl(app.descendants(matching: .any).matching(identifier: "chat." + id).firstMatch).tap()
        }

        try back()
        try openChat("attention-test")
        let first = try requireControl(app.buttons["answer.option.0"])
        let second = try requireControl(app.buttons["answer.option.1"])
        let submit = try requireControl(app.buttons["answer.submit"])
        XCTAssertTrue(first.isSelected)
        XCTAssertFalse(second.isSelected)
        XCTAssertTrue(submit.isEnabled)
        second.tap()
        XCTAssertTrue(second.wait(for: \.isSelected, toEqual: true, timeout: 5))
        XCTAssertFalse(first.isSelected)
        try requireControl(app.buttons["request.collapse"]).tap()
        XCTAssertTrue(submit.waitForNonExistence(timeout: 5))
        try requireControl(app.buttons["request.collapse"]).tap()
        XCTAssertTrue(try requireControl(submit).isEnabled)
        XCTAssertTrue(try requireControl(second).isSelected)
        XCTAssertFalse(first.isSelected)
        XCTAssertFalse(app.staticTexts["已收到回答"].exists)
        capture(app, "06-question")
        submit.tap()
        _ = try requireControl(app.staticTexts["已收到回答"])
        XCTAssertFalse(submit.exists)

        try back()
        try openChat("approval-test")
        let decline = try requireControl(app.buttons["approval.decline"])
        _ = try requireControl(app.staticTexts["echo demo"])
        capture(app, "07-approval")
        decline.tap()
        _ = try requireControl(app.staticTexts["已收到决定"])
        XCTAssertFalse(decline.exists)

        try back()
        try openChat("rich-test")
        _ = try requireControl(app.staticTexts["检查结果"])
        _ = try requireControl(app.buttons["image.AppIcon.png"].firstMatch)
        _ = try requireControl(app.buttons["code.copy"].firstMatch)
        capture(app, "08-rich")
        let tools = try requireControl(app.buttons["tool.details"])
        tools.tap()
        _ = try requireControl(app.staticTexts["echo demo"])
        tools.tap()
        try requireControl(model).tap()
        let persistent = try requireControl(app.descendants(matching: .any).matching(identifier: "model.persistent").firstMatch)
        persistent.press(forDuration: 0.8)
        _ = try requireControl(app.staticTexts["使用额度消耗更快"])
        XCTAssertTrue(persistent.isSelected)
        XCTAssertTrue(picker.label.contains("Persistent"))
        capture(app, "05-model-persistent")
        persistent.tap()
        XCTAssertTrue(persistent.wait(for: \.isSelected, toEqual: false, timeout: 5))
        XCTAssertTrue(picker.label.contains("高"))
        closeModels()

        try back()
        try openChat("legacy-test")
        try requireControl(model).tap()
        let speed = try requireControl(app.buttons["model.speed"])
        XCTAssertTrue(speed.isEnabled)
        XCTAssertFalse(speed.isSelected)
        speed.tap()
        XCTAssertTrue(speed.wait(for: \.isSelected, toEqual: true, timeout: 12))
        XCTAssertTrue(speed.label.contains("快速模式"))
        capture(app, "05-model-fast")
        closeModels()
        XCTAssertTrue(try requireControl(model).label.contains("⚡"))

        try back()
        try openChat("running-test")
        let stop = try requireControl(app.buttons["composer.stop"])
        let editor = try requireControl(app.descendants(matching: .any).matching(identifier: "composer.text").firstMatch)
        editor.tap()
        editor.typeText("queue fixture")
        try requireControl(app.buttons["composer.queue"]).tap()
        let remove = try requireControl(app.buttons["queue.remove"])
        capture(app, "09-queue")
        remove.tap()
        XCTAssertTrue(remove.waitForNonExistence(timeout: 10))
        try requireControl(stop).tap()
        try requireControl(app.buttons["确认停止"].firstMatch).tap()
        _ = try requireControl(app.staticTexts["已停止"])

        try back()
        try requireControl(app.buttons["chat.settings"]).tap()
        _ = try requireControl(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "5 小时")).firstMatch)
        capture(app, "10-settings")
        try requireControl(app.descendants(matching: .any).matching(identifier: "settings.network").firstMatch).tap()
        try requireControl(app.segmentedControls.buttons["内置 ET"].firstMatch).tap()
        _ = try requireControl(app.buttons["验证并切换"].firstMatch)
        // Display only. No network name, password or saved IP is entered.
        if app.textFields["组网名称"].waitForExistence(timeout: 2) {
            capture(app, "10-et")
            try requireControl(app.descendants(matching: .any).matching(identifier: "高级设置").firstMatch).tap()
            _ = try requireControl(app.buttons["使用官方节点"].firstMatch)
            capture(app, "10-et-advanced")
        } else {
            _ = try requireControl(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "此构建未包含内置 ET")).firstMatch)
        }
        try requireControl(app.navigationBars["连接方式"].buttons.firstMatch).tap()
        try requireControl(app.buttons["完成"]).tap()
        try requireControl(app.buttons["chat.new"]).tap()
        let create = try requireControl(app.buttons["chat.create"])
        capture(app, "11-new")
        create.tap()
        _ = try requireControl(app.staticTexts["桌面已就绪"])
        _ = try requireControl(app.staticTexts["新聊天"].firstMatch)
        #else
        throw XCTSkip("Simulator only")
        #endif
    }
}
