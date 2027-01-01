import Foundation

@main struct Integration {
    static func main() async {
        do { try await run() }
        catch {
            // The invite includes a one-time code. Never dump the input or a response.
            print("iOS gateway check failed:", LANError.message(error), (error as NSError).domain, (error as NSError).code)
            exit(1)
        }
    }

    static func easyTierBoundaries() throws {
        // All addresses and credentials below are synthetic. This test only
        // parses and renders configuration, never starts or joins a network.
        let address = try ETNetwork.endpoint("10.90.0.1")
        precondition(address.absoluteString == "https://10.90.0.1:9443")
        for bad in ["http://10.90.0.1", "10.90.0.1/24", "10.90.0.1:0", "10.90.0.1:+9443",
                    "10.90.0.1:65536", "10.90.0.1:9443/pair", "10.90.0.256", "10.90.00.1"] {
            precondition((try? ETNetwork.endpoint(bad)) == nil, "Malformed gateway address")
        }
        let secret = "quote\"\\\n[[peer]]\r\ntab\t\u{7f}end"
        let peers = "tcp://relay.example:11010\n  udp://203.0.113.2:11010 "
        let base: [String: Any] = ["name":" 测试组 ", "secret":secret, "peers":peers]
        func invite(_ fields: [String: Any]?, mode: String = "easytier") throws -> Pairing {
            var data: [String: Any] = ["address":address.absoluteString, "code":"fixture",
                "fingerprint":String(repeating: "a", count: 64), "networkMode":mode]
            data["easytier"] = fields
            let encoded = try JSONSerialization.data(withJSONObject: data)
            return try Pairing(String(decoding: encoded, as: UTF8.self))
        }
        func modify(_ changes: [String: Any]) -> [String: Any] { base.merging(changes) { _, new in new } }
        let automatic = modify(["dhcp":true, "networkCidr":"10.90.0.1/24"])
        let fixed = modify(["cidr":"10.90.0.2/24"])
        guard let network = try invite(automatic).suggestedNetwork,
              let phone = try invite(fixed).suggestedNetwork else { throw LANError.invalidNetwork }
        precondition(network.dhcp == true && network.cidr == nil && network.name == "测试组")
        precondition(phone.dhcp == false && phone.cidr == "10.90.0.2/24")
        let lan = try invite(nil, mode:"lan")
        let existing = try invite(nil, mode:"existing")
        precondition(!lan.existingNetwork && lan.suggestedNetwork == nil)
        precondition(existing.existingNetwork && existing.suggestedNetwork == nil)
        precondition((try? invite(nil)) == nil)
        precondition((try? invite(fixed, mode:"lan")) == nil)
        precondition((try? invite(automatic, mode:"existing")) == nil)

        for invalid in [
            [:], ["dhcp":true], ["dhcp":true, "networkCidr":"10.91.0.1/24"],
            ["dhcp":true, "networkCidr":"10.90.0.1/24", "cidr":"10.90.0.2/24"],
            ["dhcp":"true", "networkCidr":"10.90.0.1/24"],
            ["cidr":"10.90.0.1/24"], ["cidr":"10.90.0.0/24"], ["cidr":"10.90.0.255/24"],
            ["cidr":"10.90.1.2/24"], ["cidr":"10.90.0.2/31"], ["cidr":"10.90.0.2//24"],
            ["cidr":"10.90.0.2/24", "peers":"tcp://10.90.0.5:11010"],
            ["cidr":"10.90.0.2/24", "peers":"tcp://user@relay.example:11010"],
            ["cidr":"10.90.0.2/24", "peers":"tcp://10.90.0.999:11010"],
            ["cidr":"10.90.0.2/24", "peers":"https://example.com/relay"],
            ["cidr":"10.90.0.2/24", "secret":"bad\0value"],
            ["cidr":"10.90.0.2/24", "name":" "]
        ] as [[String: Any]] {
            precondition((try? invite(modify(invalid))) == nil, "Malformed ET invitation")
        }
        let config = try network.config(target: address, instance: "fixture", port: 41110)
        let staticConfig = try phone.config(target: address, instance: "fixture-2", port: 41111)
        precondition(config.contains("dhcp = true") && !config.contains("ipv4 = "))
        precondition(staticConfig.contains("dhcp = false") && staticConfig.contains("ipv4 = \"10.90.0.2/24\""))
        precondition(config.contains("bind_addr = \"127.0.0.1:41110\"") && config.contains("dst_addr = \"10.90.0.1:9443\""))
        precondition(config.contains("no_tun = true") && config.contains("use_smoltcp = true"))
        precondition(config.contains("enable_encryption = true") && config.contains("listeners = []"))
        let lines = config.components(separatedBy: "\n")
        precondition(lines.filter { $0 == "[[peer]]" }.count == 2)
        guard let line = lines.first(where: { $0.hasPrefix("network_secret = ") }) else { throw LANError.invalidNetwork }
        let decoded = try JSONDecoder().decode(String.self, from: Data(line.dropFirst("network_secret = ".count).utf8))
        precondition(decoded == secret && !line.contains("\u{7f}"))
        print("Swift ET invitation modes, subnet rejection, peer validation and escaped no-TUN config passed")
    }

    static func stateWindows() throws {
        let scope = Scope(computer: "first", thread: "chat")
        func wire(_ turns: [[String: Any]], order: [String]? = nil, base: Int? = nil,
                  writable: Bool = true, metadata: Bool = false) throws -> Data {
            var row: [String: Any] = ["id": scope.thread, "metadataOnly": metadata,
                "historyReady": true, "ready": writable, "writable": writable,
                "activeTurnId": "", "capabilities": ["start": writable],
                "connectionMode": writable ? "native" : "offline", "turns": turns]
            if let order { row["turnOrder"] = order }
            var snapshot: [String: Any] = ["version": base == nil ? 8 : 9,
                "desktopConnected": writable, "threads": [row]]
            if let base {
                snapshot["baseVersion"] = base
                snapshot["sync"] = "delta"
            } else if order != nil { snapshot["sync"] = "full" }
            return try JSONSerialization.data(withJSONObject: snapshot)
        }
        func read(_ bytes: Data, _ previous: ChatUpdate? = nil) throws -> ChatUpdate {
            try ChatUpdate(JSONDecoder().decode(Snapshot.self, from: bytes), scope: scope, after: previous)
        }
        let ids = (0..<50).map(String.init)
        let rows: [[String: Any]] = ids.map {
            ["id": $0, "status": "completed", "agentMessages": [String(repeating: "A", count: 8192)]]
        }
        let full = try wire(rows, order: ids)
        let first = try read(full)
        let oldServer = try read(wire(rows))
        precondition(oldServer.thread.turns == first.thread.turns)
        let unchanged = try read(wire([], order: ids, base: 8), first)
        precondition(unchanged.thread == first.thread && unchanged.version == 9)
        let replacement = String(repeating: "B", count: 8192)
        let change: [String: Any] = ["id": "49", "status": "completed", "agentMessages": [replacement]]
        let delta = try wire([change], order: ids, base: 8)
        let latest = try read(delta, first)
        precondition(latest.thread.turns.last?.agentMessages == [replacement])
        precondition(latest.thread.turns.count == 50 && latest.thread.turns[48] == first.thread.turns[48])
        let reordered = try read(wire([], order: ["49","3"], base: 9, writable: false), latest)
        precondition(reordered.thread.turns.map(\.id) == ["49","3"])
        precondition(!reordered.connected && !reordered.thread.live && reordered.thread.operation == nil)
        let emptied = try read(wire([], order: [], base: 9), reordered)
        precondition(emptied.thread.turns.isEmpty)
        for invalid in [
            try wire([], order: ids, base: 7),
            try wire([], base: 8), try wire([], order: ["missing"], base: 8),
            try wire([], order: ["1","1"], base: 8),
            try wire([change, change], order: ids, base: 8),
            try wire([change], order: ["3"], base: 8)
        ] {
            do { _ = try read(invalid, first); fatalError("Accepted invalid delta") }
            catch is ChatUpdate.MissingBaseline {}
        }
        let decoded = try JSONDecoder().decode(Snapshot.self, from: delta)
        let other = Scope(computer: "second", thread: scope.thread)
        precondition((try? ChatUpdate(decoded, scope: other, after: first)) == nil)
        precondition((try? decoded.selected(scope.thread)) == nil)
        precondition((try? read(delta)) == nil)
        precondition((try? read(wire([], order: ids, base: 8, metadata: true), first)) == nil)
        print("Swift state windows passed: full \(full.count) bytes, one-turn patch \(delta.count) bytes")
    }

    static func replyReveal() throws {
        let scope = Scope(computer: "first", thread: "chat")
        func snapshot(_ text: String?, after prior: ChatUpdate? = nil,
                      row: [String: Any] = [:], status: String = "inProgress",
                      connected: Bool = true, computer: String = "first",
                      prompt: Bool = true, hasTurn: Bool = true, activeID: String? = nil) throws -> ChatUpdate {
            var timeline: [[String: Any]] = prompt ? [["id":"user","type":"user","text":"提问"]] : []
            if let text {
                let message: [String: Any] = ["id":"reply", "type":"message", "text":text]
                timeline.append(message.merging(row) { _, new in new })
            }
            let turn: [String: Any] = ["id":"turn","status":status,"timeline":timeline]
            let thread: [String: Any] = ["id":scope.thread, "metadataOnly":false, "connectionMode":"native",
                "ready":true, "writable":true, "capabilities":[:], "historyReady":true,
                "activeTurnId":activeID ?? (status == "inProgress" ? "turn" : ""),
                "turnOrder":hasTurn ? ["turn"] : [], "turns":hasTurn ? [turn] : []]
            var state: [String: Any] = ["threads":[thread], "desktopConnected":connected,
                "version":(prior?.version ?? 0) + 1, "sync":prior == nil ? "full" : "delta"]
            state["baseVersion"] = prior?.version
            let data = try JSONSerialization.data(withJSONObject: state)
            return try ChatUpdate(JSONDecoder().decode(Snapshot.self, from: data),
                                  scope: Scope(computer: computer, thread: scope.thread), after: prior)
        }
        func next(_ old: ChatUpdate?, _ update: ChatUpdate, _ plan: ReplyReveal? = nil,
                  at time: TimeInterval = 10) -> ReplyReveal? {
            ReplyReveal.next(from: old, to: update, carrying: plan, reduceMotion: false, now: time)
        }
        let waiting = try snapshot(nil)
        let text = "中👩🏽‍💻e\u{301}国🇨🇳"
        let first = try snapshot(text, after: waiting)
        let other = try snapshot(nil, computer: "second")
        let resync = try snapshot(text)
        precondition(next(nil, first) == nil && next(other, first) == nil && next(waiting, resync) == nil)
        precondition(ReplyReveal.next(from: waiting, to: first, carrying: nil, reduceMotion: true, now: 10) == nil)
        guard let plan = next(waiting, first) else { fatalError("Missing live reply") }
        for i in 0..<text.count {
            let frame = plan.rendered(at: 10.001 + 0.033 * Double(i))
            precondition(String(frame.characters) == String(text.prefix(i + 1)))
        }
        precondition(!plan.finished(at: 10.25) && plan.finished(at: 10.4))
        let same = try snapshot(text, after: first)
        precondition(next(first, same, plan) === plan)
        let body = text + " **加粗** [链接](https://example.org) " + String(repeating: "正文", count: 1000)
        let longer = try snapshot(body, after: first)
        guard let more = next(first, longer, plan, at: 10.075) else { fatalError("Missing append") }
        precondition(more.visible(at: 10.075) == plan.visible(at: 10.075))
        precondition(more.visible(at: 10.4) < more.count && more.visible(at: 16.1) == more.count)
        precondition(more.rendered(at: 16.2) == MarkdownBlock.inline(body))
        precondition(more.rendered(at: 10.16).runs.contains { $0.link?.host == "example.org" })
        let burst = try snapshot(body, after: waiting)
        guard let large = next(waiting, burst) else { fatalError("Missing burst") }
        precondition(large.visible(at: 10) == 1 && large.visible(at: 15.8) == large.count)
        var last = 1
        for tick in 1...174 {
            let shown = large.visible(at: 10.001 + Double(tick) * 0.033)
            precondition((11...12).contains(shown - last), "Unexpected burst or tail flush")
            last = shown
        }
        precondition(last == large.count)

        // The first assistant text may arrive in the terminal snapshot,
        // after the active ID is cleared and the message is timestamped.
        let whole = String(repeating: "字", count: 200)
        let done = try snapshot(whole, after: waiting, row: ["completedAtMs":100], status: "completed")
        guard let final = next(waiting, done) else { fatalError("Missed single-packet reply") }
        precondition(final.visible(at: 10) == 1 && (95...110).contains(final.visible(at: 13)))
        precondition(final.visible(at: 15) < 200 && final.finished(at: 16))
        let repeated = try snapshot(whole, after: done, status: "completed")
        precondition(next(done, repeated, final, at: 11) === final)
        precondition(next(done, repeated, final, at: 17)?.visible(at: 17) == 200)
        precondition(next(done, repeated) == nil && next(nil, done) == nil)
        let empty = try snapshot(nil, prompt: false)
        let idOnly = try snapshot(nil, hasTurn: false)
        let otherTurn = try snapshot(nil, activeID: "old")
        precondition(next(empty, done) != nil && next(idOnly, done) != nil && next(otherTurn, done) == nil)

        let stamped = try snapshot(text, after: first, row: ["completedAtMs":100])
        let completed = try snapshot(text, after: stamped, row: ["phase":"final_answer"], status:"completed")
        precondition(next(first, stamped, plan, at: 10.06) === plan)
        precondition(next(stamped, completed, plan, at: 10.07) === plan)
        let appended = try snapshot(body, after: first, row:["completedAtMs":100], status:"completed")
        guard let tail = next(first, appended, plan, at: 10.075) else { fatalError("Skipped terminal append") }
        precondition(tail.rendered(at: 10.075) == plan.rendered(at: 10.075))
        precondition(tail.visible(at: 10.5) < tail.count && tail.rendered(at: 16.2) == MarkdownBlock.inline(body))

        let paragraphs = try snapshot("首段正文\n\n**尾段**\n\n```swift\nlet a = 1\n```", after: waiting, status: "completed")
        guard let multi = next(waiting, paragraphs) else { fatalError("Missing paragraphs") }
        precondition(multi.visibleBlocks(at: 10) == 1 && String(multi.rendered(at: 10).characters) == "首")
        precondition(multi.visibleBlocks(at: 10.14) == 2 && String(multi.rendered(block:1, at: 10.14).characters) == "尾")
        precondition(multi.visibleBlocks(at: 10.2) == 3 && multi.rendered(block:1, at: 11) == MarkdownBlock.inline("**尾段**"))
        for update in [
            try snapshot("替换", after: first), try snapshot(body, after: first, connected: false),
            try snapshot(body, after: first, row: ["id":"different"]),
            try snapshot(body, after: first, status: "failed"),
            try snapshot(body, after: first, status: "completed", activeID: "new"),
            try snapshot(body, after: first, status: "interrupted")
        ] { precondition(next(first, update, plan) == nil) }
        for update in [
            try snapshot("```swift\nlet a = 1", after: waiting),
            try snapshot("选项", after: waiting, row: ["delivery":"async"]),
            try snapshot("命令", after: waiting, row: ["type":"tool"]),
            try snapshot("插话", after: waiting, row: ["type":"user"]),
            try snapshot("选项", after: waiting, row: ["delivery":"async"], status:"completed")
        ] { precondition(next(waiting, update) == nil) }
        let progress = try snapshot("正在检查当前会话", after: waiting, row: ["phase":"commentary"])
        guard let comment = next(waiting, progress) else { fatalError("Missing progress fade") }
        precondition(comment.visible(at: 10) == comment.count && comment.finished(at: 10.16))
        print("Swift live and single-packet replies, pacing, graphemes, rich text, completion and resync passed")
    }

    static func run() async throws {
        try replyReveal()
        try stateWindows()
        try easyTierBoundaries()
        guard let raw = readLine() else { throw LANError.invalidPairing }
        let qr = try Pairing(raw)
        guard qr.address.host == "127.0.0.1" else { throw LANError.invalidPairing }
        var bad = try JSONSerialization.jsonObject(with: Data(raw.utf8)) as! [String: Any]
        for (key, value) in [("address","http://127.0.0.1"), ("address","https://127.0.0.1/path"),
                             ("address","https://user@127.0.0.1"), ("address","https://127.0.0.1:65536"),
                             ("fingerprint","abc"), ("code",""), ("networkMode","unknown"),
                             ("expiresAt","2000-01-01T00:00:00.000Z")] {
            var fields = bad
            fields[key] = value
            let input = try JSONSerialization.data(withJSONObject: fields)
            precondition((try? Pairing(String(decoding: input, as: UTF8.self))) == nil)
        }
        bad["fingerprint"] = String(repeating: "0", count: 64)
        let badQR = try Pairing(String(decoding: JSONSerialization.data(withJSONObject: bad), as: UTF8.self))
        do {
            _ = try await Gateway.pair(badQR, replacing: nil)
            fatalError("Invalid fingerprint was accepted")
        } catch is URLError { print("Incorrect leaf pin rejected") }
        let computer = try await Gateway.pair(qr, replacing: nil)
        let api = Gateway(computer)
        let catalog = try await api.chats()
        precondition(catalog.contains { $0.id == "mobile-test" })
        try await api.select("history-only")
        let initial = try await api.foregroundUpdate("history-only")
        let history = initial.thread
        precondition(history.historyReady && !history.live && history.operation == nil)
        try await api.select("mobile-test")
        let before = try await api.foregroundUpdate("mobile-test", after: initial)
        let thread = before.thread
        let hint = thread.suggestion(draft: "", busy: false, sentTurn: nil)
        precondition(hint?.contains("\n") == true && thread.turns.last?.id == "turn-one")
        precondition(thread.suggestion(draft: "草稿", busy: false, sentTurn: nil) == nil)
        precondition(thread.suggestion(draft: "", busy: false, sentTurn: "turn-one") == nil)
        precondition(thread.suggestion(draft: "", busy: true, sentTurn: nil) == nil)
        guard let op = Operation(computer: computer.id, conversation: thread), op.op == "start"
        else { throw LANError.mismatched }
        precondition(Receipt(status: "accepted", op: "start", threadId: "other").outcome(op) == "unknown")
        precondition(Receipt(status: "accepted", op: "steer", threadId: op.scope.thread).outcome(op) == "unknown")
        precondition((try? op.body("   ")) == nil)
        precondition((try? op.body(String(repeating: "🪴", count: 8001))) == nil)
        precondition((try? op.body("正常"))?["turnId"] == nil)
        let usage = try await api.usage()
        precondition(usage.primary?.remainingPercent == 80 && usage.secondary?.remainingPercent == 60)
        let models = try await api.models(thread.id)
        precondition(models.modelSelectionMode == "nextTurn" && models.current?.effort == "high")
        let next = ModelCatalog.Option(model: "gpt-5.4-astra", displayName: "null", defaultEffort: "high",
            efforts: ["low", "high", "max", "ultra", "persistent"], serviceTiers: [.init(id: "priority")])
        precondition(next.name == "GPT-5.4 Astra" && next.priority)
        precondition(next.initial(preferred: "low") == "low" && next.initial(preferred: "medium") == "high")
        precondition(next.sliderLevels(current: "high", nextTurn: true) == ["low", "high", "ultra"])
        precondition(next.sliderLevels(current: "max", nextTurn: true) == ["low", "high", "max", "ultra"])
        precondition(next.sliderLevels(current: "high", nextTurn: false).last == "persistent")
        precondition(ModelChoice.level("persistent") == "Persistent" && ModelChoice.level("xhigh") == "极高")
        let choice = ModelChoice(model: "gpt-5.4-mini", effort: "low", serviceTier: nil)
        precondition(models.models.contains { $0.id == choice.model && $0.efforts.contains(choice.effort) })
        let steer = Operation(scope: op.scope, op: "steer", turnId: "turn-one")
        let queue = Operation(scope: op.scope, op: "queue")
        precondition((try? steer.body("change", model: choice)) == nil)
        precondition((try? queue.body("wait", model: choice)) == nil)
        precondition((try? queue.body("wait", skill: "x")) == nil)
        let skills = try await api.skills(thread.id)
        precondition(skills.first?.name == "demo")
        let text = try LocalFile("sample.txt", data: Data("浏览联调文件".utf8))
        let cancelled = try await api.upload(text, to: thread.id)
        await api.discardUploads([cancelled], in: thread.id)
        let file = try await api.upload(text, to: thread.id)
        let message = "Swift 回环测试"
        let fields = try op.body(message, files: [file], skill: skills.first?.id, model: choice)
        precondition(fields["serviceTier"] == nil)
        try await api.submit(op, fields: fields)
        let outcome = try await api.receipt(op)
        precondition(outcome == "accepted")
        let updated = try await api.foregroundUpdate("mobile-test", after: before).thread
        let complete = try await api.state().selected("mobile-test")
        precondition(updated.turns == complete.turns && updated.turns.map(\.id) == ["turn-one", "turn-two"])
        precondition(updated.turns.last?.id == "turn-two" && updated.turns.last?.input == message)
        precondition(updated.promptSuggestion == nil && updated.turns.last?.agentMessages?.last == "OK")
        precondition(updated.model == choice.model && updated.reasoningEffort == choice.effort)
        guard let ref = updated.turns.last?.timeline?.first?.files?.first else { throw LANError.mismatched }
        let bytes = try await api.file(ref, in: thread.id)
        precondition(bytes == text.data)
        let form = #"{"id":42,"turnId":"t","questions":[{"id":"q","title":"choose","isOther":false,"options":[{"label":"A"}]},{"id":"two","title":"describe","isSecret":true}]}"#
        let question = try JSONDecoder().decode(QuestionRequest.self, from: Data(form.utf8))
        let defaults = #"{"id":1,"turnId":"t","questions":[{"id":"normal","title":"choose","isOther":true,"options":[{"label":"A"},{"label":"B"}]},{"id":"secret","title":"secret","isSecret":true,"options":[{"label":"private"}]},{"id":"free","title":"notes","options":[]}]}"#
        let request = try JSONDecoder().decode(QuestionRequest.self, from: Data(defaults.utf8))
        var draft = QuestionDraft(request)
        precondition(draft.values == ["normal":"A"] && draft.choices == ["normal":0])
        precondition(request.reply(draft.values) == nil)
        draft.edit("other", for: request.questions[0])
        precondition(draft.choices["normal"] == nil && draft.values["normal"] == "other")
        draft.choose(1, for: request.questions[0])
        draft.choose(0, for: request.questions[1])
        draft.edit("notes", for: request.questions[2])
        precondition(request.reply(draft.values) != nil)
        draft.clearSecrets(request)
        precondition(draft.values == ["normal":"B", "free":"notes"] && draft.choices == ["normal":1])
        precondition(question.reply(["q":"A"]) == nil)
        precondition(question.reply(["q":"B","two":"yes"]) == nil)
        precondition(question.reply(["q":"A","two":" "]) == nil)
        let answer = question.reply(["q":"A","two":"yes"])
        precondition(answer?["requestId"] as? Int == 42)
        let answers = answer?["answers"] as? [String: [String: [String]]]
        precondition(answers?["two"]?["answers"] == ["yes"])
        print("Swift loopback passed: pairing, history, recommendation, usage, models, skills, files, answers, send and receipt")
    }
}
