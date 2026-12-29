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

    static func run() async throws {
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
        let history = try await api.state().selected("history-only")
        precondition(history.historyReady && !history.live && history.operation == nil)
        try await api.select("mobile-test")
        let thread = try await api.state().selected("mobile-test")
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
        let updated = try await api.state().selected("mobile-test")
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
