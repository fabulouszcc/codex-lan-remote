import SwiftUI

@MainActor final class Store: ObservableObject {
    @Published private(set) var vault = Vault()
    @Published private(set) var api: Gateway?
    @Published var storageError = false
    @Published var drafts: [Scope: String] = [:]
    @Published private(set) var busy: Set<Scope> = []
    @Published private(set) var notices: [Scope: String] = [:]
    @Published private(set) var sentTurn: [Scope: String] = [:]
    @Published var models = [Scope: ModelChoice]()
    @Published var attachments = [Scope: [LocalFile]]()
    @Published var skills = [Scope: Skill]()
    private var submissions: [String: String] = [:]

    var computer: Computer? { vault.computers.first { $0.id == api?.fingerprint } }

    init() { restore() }

    func restore() {
        do {
            vault = try Vault.load()
            let current = vault.computers.first { $0.id == vault.selectedComputer }
            api = (current ?? vault.computers.first).map(Gateway.init)
            storageError = false
        } catch { storageError = true }
    }

    func choose(_ device: Computer) {
        guard busy.isEmpty, let saved = vault.computers.first(where: { $0.id == device.id }) else { return }
        if vault.selectedComputer != saved.id {
            var updated = vault
            updated.selectedComputer = saved.id
            do { try updated.save(); vault = updated }
            catch { storageError = true; return }
        }
        api = Gateway(saved)
    }

    func reconnect(_ device: Computer, address: URL, network: ETNetwork?) async throws {
        guard let current = api, current.fingerprint == device.id, busy.isEmpty else { throw LANError.mismatched }
        let candidate = Computer(id: device.id, name: device.name, address: address, token: device.token,
                                 lanAddress: network == nil ? address : (device.lanAddress ?? (device.viaET == true ? nil : device.address)),
                                 etAddress: network != nil ? address : device.etAddress,
                                 network: network ?? device.network, viaET: network != nil)
        let channel = Gateway(candidate)
        _ = try await channel.catalog()
        try Task.checkCancellation()
        guard api === current, busy.isEmpty, let index = vault.computers.firstIndex(where: { $0.id == device.id })
        else { throw LANError.mismatched }
        var next = vault
        next.computers[index] = candidate
        try next.save()
        vault = next
        api = channel
    }

    func pair(_ pairing: Pairing, network: ETNetwork? = nil) async throws {
        guard !storageError, busy.isEmpty else { throw LANError.credentials }
        guard !vault.pending.contains(where: { $0.scope.computer == pairing.fingerprint }) else {
            throw LANError.pendingReceipt
        }
        let previous = vault.computers.first { $0.id == pairing.fingerprint }
        let computer = try await Gateway.pair(pairing, replacing: previous, network: network)
        var next = vault
        next.computers.removeAll { $0.id == computer.id }
        next.computers.insert(computer, at: 0)
        next.selectedComputer = computer.id
        try next.save()
        vault = next
        choose(computer)
    }

    func forget(_ device: Computer) {
        guard busy.isEmpty, !vault.pending.contains(where: { $0.scope.computer == device.id }) else { return }
        var next = vault
        next.computers.removeAll { $0.id == device.id }
        if next.selectedComputer == device.id { next.selectedComputer = next.computers.first?.id }
        do {
            try next.save()
            vault = next
            models = models.filter { $0.key.computer != device.id }
            attachments = attachments.filter { $0.key.computer != device.id }
            skills = skills.filter { $0.key.computer != device.id }
            drafts = drafts.filter { $0.key.computer != device.id }
            notices = notices.filter { $0.key.computer != device.id }
            sentTurn = sentTurn.filter { $0.key.computer != device.id }
            if api?.fingerprint == device.id { api = next.computers.first.map(Gateway.init) }
        } catch { storageError = true }
    }

    func pending(_ scope: Scope) -> Operation? { vault.pending.first { $0.scope == scope } }

    func attach(_ files: [LocalFile], scope: Scope) throws {
        guard !busy.contains(scope), pending(scope) == nil, api?.fingerprint == scope.computer
        else { throw LANError.mismatched }
        let combined = (attachments[scope] ?? []) + files
        guard combined.count <= 8, combined.reduce(0, { $0 + $1.data.count }) <= LocalFile.limit * 2
        else { throw LANError.attachmentLimit }
        attachments[scope] = combined
    }

    func canSend(_ conversation: Conversation, scope: Scope, queued: Bool = false) -> Bool {
        let text = drafts[scope] ?? ""
        let skill = skills[scope]
        let hasFiles = attachments[scope]?.isEmpty == false
        guard api?.fingerprint == scope.computer, conversation.id == scope.thread,
              !busy.contains(scope), pending(scope) == nil, text.utf16.count <= 16_000,
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || hasFiles || skill != nil,
              skill == nil || (!queued && conversation.allows("skills")),
              !hasFiles || conversation.allows(queued ? "queueAttachments" : "attachments")
        else { return false }
        if queued { return conversation.allows("queue") && !conversation.activeTurnId.isEmpty }
        return conversation.operation != nil
    }

    func send(_ conversation: Conversation, scope: Scope, queued: Bool = false) async {
        guard let api, canSend(conversation, scope: scope, queued: queued),
              let op = queued ? "queue" : conversation.operation else { return }
        let operation = Operation(scope: scope, op: op, turnId: op == "steer" ? conversation.activeTurnId : nil,
                                  sourceTurn: conversation.turns.last?.id)
        let text = drafts[scope] ?? ""
        let choice = op == "start" && conversation.nextTurn && conversation.allows("model") ? models[scope] : nil
        busy.insert(scope)
        defer { busy.remove(scope) }
        var uploaded = [String]()
        do {
            let files = attachments[scope] ?? []
            for (index, file) in files.enumerated() {
                notices[scope] = "正在上传附件 \(index + 1) / \(files.count)"
                uploaded.append(try await api.upload(file, to: scope.thread))
            }
            let fields = try operation.body(text, files: uploaded, skill: skills[scope]?.id, model: choice)
            submissions[operation.id] = text
            let accepted = await dispatch(operation, on: api, fields: fields)
            if accepted == false { await api.discardUploads(uploaded, in: scope.thread) }
        } catch {
            notices[scope] = LANError.message(error)
            await api.discardUploads(uploaded, in: scope.thread)
        }
    }

    @discardableResult
    func control(_ op: String, thread: Conversation, scope: Scope, turn: String? = nil,
                 fields: [String: Any] = [:]) async -> Bool {
        let capability = ["approve": "approvals", "queue-remove": "queue"][op] ?? op
        guard let api, api.fingerprint == scope.computer, thread.id == scope.thread,
              !busy.contains(scope), pending(scope) == nil, thread.allows(capability),
              turn == nil || (!thread.activeTurnId.isEmpty && turn == thread.activeTurnId)
        else { return false }
        busy.insert(scope)
        defer { busy.remove(scope) }
        return await dispatch(Operation(scope: scope, op: op, turnId: turn), on: api, fields: fields) == true
    }

    // Persist only receipt metadata. The answer, model, attachment bytes and
    // draft stay out of the keychain and are never replayed after a timeout.
    private func dispatch(_ operation: Operation, on api: Gateway, fields: [String: Any]) async -> Bool? {
        let scope = operation.scope
        do {
            var next = vault
            next.pending.append(operation)
            try next.save()
            vault = next
        } catch {
            notices[scope] = LANError.credentials.localizedDescription
            submissions[operation.id] = nil
            return false
        }
        notices[scope] = nil
        do {
            try await api.submit(operation, fields: fields)
            settle(operation, accepted: true)
            return true
        } catch LANError.notDelivered {
            settle(operation, accepted: false)
            return false
        } catch {
            // An interrupted HTTP response is not proof of failure.
            return await lookup(operation, on: api)
        }
    }

    func reconcile(_ scope: Scope) async {
        guard let api, api.fingerprint == scope.computer, let op = pending(scope), !busy.contains(scope) else { return }
        busy.insert(scope)
        defer { busy.remove(scope) }
        await lookup(op, on: api)
    }

    @discardableResult private func lookup(_ op: Operation, on api: Gateway) async -> Bool? {
        switch try? await api.receipt(op) {
        case "accepted": settle(op, accepted: true); return true
        case "failed": settle(op, accepted: false); return false
        case "pending": notices[op.scope] = "电脑正在处理，请稍后核对回执。"
        default: notices[op.scope] = "结果未知，请核对原聊天。不会自动重发。"
        }
        return nil
    }

    func settle(_ op: Operation, accepted: Bool?) {
        let scope = op.scope
        guard pending(scope)?.id == op.id else { return }
        var next = vault
        next.pending.removeAll { $0.id == op.id }
        do { try next.save() }
        catch { notices[scope] = LANError.credentials.localizedDescription; return }
        vault = next
        let original = submissions.removeValue(forKey: op.id)
        if accepted == true {
            if op.message {
                if original == drafts[scope] { drafts[scope] = nil }
                attachments[scope] = nil
                skills[scope] = nil
                if op.op == "start" { models[scope] = nil }
                sentTurn[scope] = op.sourceTurn
            }
            notices[scope] = "桌面已接收"
        } else if accepted == false {
            notices[scope] = op.message ? LANError.notDelivered.localizedDescription : "电脑未接收操作，请重新同步后核对。"
        } else {
            notices[scope] = "已清除本地回执，不会自动重发。"
        }
    }
}
