import Foundation

enum LANError: LocalizedError {
    case invalidNetwork, networkUnavailable, pendingReceipt
    case invalidPairing, expired, unsupported, credentials, mismatched, notDelivered, request(Int), attachmentLimit
    var errorDescription: String? {
        switch self {
        case .attachmentLimit: return "每次最多 8 个非空附件，单个不超过 32 MB，合计不超过 64 MB。"
        case .pendingReceipt: return "请先在这台电脑的原聊天里核对待确认回执，再重新配对。"
        case .invalidNetwork: return "请核对电脑地址、组网名称、节点和虚拟网段。"
        case .networkUnavailable: return "内置 EasyTier 未能启动，请检查组网配置或使用已有网络。"
        case .invalidPairing: return "请使用电脑端生成的完整配对信息。"
        case .expired: return "配对码已过期，请在电脑端重新生成。"
        case .unsupported: return "请检查电脑端插件版本。"
        case .credentials: return "无法读取或保存钥匙串，请解锁设备并重试。"
        case .mismatched: return "电脑或聊天已变化，请重新连接核对。"
        case .notDelivered: return "电脑未接收消息，草稿已保留。"
        case .request(401): return "配对已失效，请重新配对。"
        case .request(403): return "请检查配对码或电脑上的聊天权限。"
        case .request(429): return "操作过于频繁，请稍后再试。"
        case .request(let status): return "电脑请求失败（\(status)）。"
        }
    }

    static func message(_ error: Error) -> String {
        if let issue = error as? LANError { return issue.localizedDescription }
        if let reason = error as? URLError, [.cancelled, .serverCertificateUntrusted, .secureConnectionFailed,
           .userCancelledAuthentication, .serverCertificateHasBadDate].contains(reason.code) {
            return "无法验证电脑证书，请核对配对信息和设备时间。"
        }
        return "无法连接电脑，请检查局域网权限、组网和电脑端服务。"
    }
}

struct Pairing {
    let address: URL
    let fingerprint: String
    let code: String
    let expires: Date?
    let existingNetwork: Bool
    let suggestedNetwork: ETNetwork?

    init(_ source: String, now: Date = Date()) throws {
        guard source.utf8.count <= 16_384,
              let raw = try? JSONSerialization.jsonObject(with: Data(source.utf8)) as? [String: Any],
              let input = raw["address"] as? String, let pin = raw["fingerprint"] as? String,
              let code = raw["code"] as? String, code.wholeMatch(of: #/[A-Za-z0-9_-]{1,128}/#) != nil,
              let mode = (raw["networkMode"] ?? "existing") as? String,
              ["existing", "lan", "easytier"].contains(mode)
        else { throw LANError.invalidPairing }
        // The plugin emits explicit IPv4 endpoints. Do not accept URL credentials,
        // path prefixes, encoded hostnames or a replacement gateway URL.
        guard let parts = input.wholeMatch(of: #/https:\/\/([0-9.]+)(?::([0-9]{1,5}))?\/?/#),
              let port = Int(parts.2 ?? "9443"), (1...65535).contains(port)
        else { throw LANError.invalidPairing }
        let octets = parts.1.split(separator: ".", omittingEmptySubsequences: false)
        guard octets.count == 4, octets.allSatisfy({ part in
            guard let number = UInt8(part) else { return false }
            return String(number) == part
        }), let address = URL(string: "https://\(parts.1):\(port)") else { throw LANError.invalidPairing }
        let fingerprint = pin.filter { !$0.isWhitespace && $0 != ":" }.lowercased()
        guard fingerprint.wholeMatch(of: #/[0-9a-f]{64}/#) != nil else { throw LANError.invalidPairing }
        var expiry: Date?
        if let field = raw["expiresAt"] {
            if let value = field as? Double {
                expiry = Date(timeIntervalSince1970: value / 1000)
            } else if let iso = field as? String {
                let formatter = ISO8601DateFormatter()
                formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
                expiry = formatter.date(from: iso) ?? ISO8601DateFormatter().date(from: iso)
            }
            guard let expiry else { throw LANError.invalidPairing }
            guard expiry > now else { throw LANError.expired }
        }
        self.expires = expiry
        self.address = address
        self.code = code
        self.fingerprint = fingerprint
        // An invitation alone must never start a node or persist credentials.
        if mode == "easytier" {
            // The desktop exports either explicit DHCP + networkCidr, or
            // a phone cidr without a DHCP flag. Never guess a QR subnet.
            guard let fields = raw["easytier"] as? [String: Any],
                  let data = try? JSONSerialization.data(withJSONObject: fields),
                  let settings = try? JSONDecoder().decode(ETNetwork.self, from: data),
                  fields["dhcp"] == nil || settings.dhcp != nil else { throw LANError.invalidNetwork }
            if settings.dhcp == true {
                guard settings.networkCidr != nil, fields["cidr"] == nil else { throw LANError.invalidNetwork }
            } else {
                guard settings.cidr != nil, fields["networkCidr"] == nil else { throw LANError.invalidNetwork }
            }
            suggestedNetwork = try settings.validated(address)
        } else {
            guard raw["easytier"] == nil else { throw LANError.invalidNetwork }
            suggestedNetwork = nil
        }
        self.existingNetwork = mode != "lan"
    }
}

struct Computer: Codable, Identifiable {
    let id: String // SHA-256 of the pinned leaf certificate
    let name: String
    let address: URL
    let token: String
    var lanAddress: URL? = nil
    var etAddress: URL? = nil
    var network: ETNetwork? = nil
    var viaET: Bool? = nil
}

struct Chat: Decodable, Identifiable, Hashable {
    let id: String
    let name: String
    let groupName: String?
    let groupId: String?
    let ready: Bool?
}

struct TranscriptItem: Decodable, Equatable {
    let type: String
    let text: String?
    let title: String?
    var id, phase, delivery: String?
    var completedAtMs: Double?
    var files: [FileRef]?
    var quotes: [String]?
    var toolType, status, input, output, desktopLabel, desktopIcon, action, actionLabel, agentName, activityLabel: String?
    var activityGroup, agentAvatar, actionCount: Int?
    var truncated: Bool?
}

struct Turn: Decodable, Identifiable, Equatable {
    let id: String
    let status: String
    let timeline: [TranscriptItem]?
    let input: String?
    let agentMessages: [String]?
    let failureReason: String?
    let startedAtMs, durationMs: Double?

    var rows: [TranscriptItem] {
        if let timeline, !timeline.isEmpty { return timeline }
        var rows = [TranscriptItem]()
        if let input, !input.isEmpty { rows.append(.init(type: "user", text: input, title: nil)) }
        rows += (agentMessages ?? []).map { .init(type: "message", text: $0, title: nil) }
        return rows
    }
}

struct Conversation: Decodable, Equatable {
    struct Prompt: Decodable, Equatable { let turnId: String; let text: String }
    struct Activity: Decodable, Equatable {
        let label, summary: String?
        let persistent: Bool?
        let startedAtMs: Double?
    }
    struct Alert: Decodable, Equatable { let title, message: String? }
    struct Queued: Decodable, Identifiable, Equatable { let id, text: String; let removable: Bool? }
    let id: String
    let metadataOnly: Bool?
    let historyReady: Bool
    let ready: Bool
    let writable: Bool
    let capabilities: [String: Bool]
    let activeTurnId: String
    let connectionMode: String
    fileprivate(set) var turns: [Turn]
    fileprivate let turnOrder: [String]?
    let model, reasoningEffort, serviceTier: String?
    let promptSuggestion: Prompt?
    let activity: Activity?
    let modelSelectionMode: String?
    let questions: [QuestionRequest]?
    let approvals: [Approval]?
    let attentionRequests: [Alert]?
    let queuedMessages: [Queued]?

    var live: Bool { ready && connectionMode != "offline" && metadataOnly != true }
    var waiting: Bool {
        questions?.isEmpty == false || approvals?.isEmpty == false || attentionRequests?.isEmpty == false
    }
    func allows(_ capability: String) -> Bool { live && capabilities[capability] == true }
    var nextTurn: Bool { modelSelectionMode == "nextTurn" || connectionMode == "native" }
    var operation: String? {
        let key = activeTurnId.isEmpty ? "start" : "steer"
        return live && writable && !waiting && capabilities[key] == true ? key : nil
    }
    func suggestion(draft: String, busy: Bool, sentTurn: String?) -> String? {
        guard !busy, draft.isEmpty, operation == "start", queuedMessages?.isEmpty != false,
              let last = turns.last, last.status == "completed", !last.id.isEmpty, last.id != sentTurn,
              let hint = promptSuggestion, hint.turnId == last.id, hint.text.utf16.count <= 16_000,
              !hint.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return hint.text
    }
}

struct Snapshot: Decodable {
    let desktopConnected: Bool
    let version: Int
    let threads: [Conversation]
    let sync: String?
    let baseVersion: Int?

    func selected(_ id: String) throws -> Conversation {
        guard sync == nil || sync == "full" else { throw LANError.unsupported }
        return try selectedRow(id)
    }

    fileprivate func selectedRow(_ id: String) throws -> Conversation {
        guard let row = threads.first(where: { $0.id == id && $0.metadataOnly == false })
        else { throw LANError.mismatched }
        return row
    }
}

// This baseline belongs to a single foreground subscription. Only unchanged
// turns can be reused. All permissions, requests and runtime flags are fresh.
struct ChatUpdate {
    struct MissingBaseline: Error {}
    let scope: Scope
    let version: Int
    let connected: Bool
    let incremental: Bool
    let thread: Conversation

    init(_ state: Snapshot, scope: Scope, after previous: ChatUpdate? = nil) throws {
        self.scope = scope
        version = state.version
        connected = state.desktopConnected
        // A full resync (including a missing delta baseline) is history.
        incremental = state.sync == "delta" || (state.sync == nil && previous?.scope == scope)
        guard state.sync == "delta" else {
            thread = try state.selected(scope.thread)
            if let order = thread.turnOrder,
               order != thread.turns.map(\.id) || Set(order).count != order.count || order.contains("") {
                throw LANError.mismatched
            }
            return
        }
        var row = try state.selectedRow(scope.thread)
        guard let previous, previous.scope == scope, state.baseVersion == previous.version,
              let order = row.turnOrder else { throw MissingBaseline() }
        if row.turns.isEmpty, order == previous.thread.turnOrder {
            row.turns = previous.thread.turns
        } else {
            let ids = Set(order)
            guard ids.count == order.count, !ids.contains("") else { throw MissingBaseline() }
            var turns = [String: Turn]()
            for turn in row.turns {
                guard ids.contains(turn.id), turns.updateValue(turn, forKey: turn.id) == nil
                else { throw MissingBaseline() }
            }
            for old in previous.thread.turns where turns[old.id] == nil {
                turns[old.id] = old
            }
            row.turns = try order.map { id in
                guard let turn = turns[id] else { throw MissingBaseline() }
                return turn
            }
        }
        thread = row
    }
}

struct Scope: Hashable, Codable {
    let computer: String
    let thread: String
}

struct Operation: Codable, Identifiable {
    let id: String
    let scope: Scope
    let op: String
    let turnId: String?
    let sourceTurn: String?

    init(scope: Scope, op: String, turnId: String? = nil, sourceTurn: String? = nil) {
        self.id = UUID().uuidString
        self.scope = scope
        self.op = op
        self.turnId = turnId
        self.sourceTurn = sourceTurn
    }

    init?(computer: String, conversation: Conversation) {
        guard let op = conversation.operation else { return nil }
        self.init(scope: Scope(computer: computer, thread: conversation.id), op: op,
                  turnId: op == "steer" ? conversation.activeTurnId : nil, sourceTurn: conversation.turns.last?.id)
    }

    var message: Bool { ["start", "steer", "queue"].contains(op) }

    func body(_ text: String, files: [String] = [], skill: String? = nil,
              model: ModelChoice? = nil) throws -> [String: Any] {
        guard message, text.utf16.count <= 16_000,
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !files.isEmpty || skill != nil,
              files.count <= 8, op != "queue" || skill == nil, op == "start" || model == nil
        else { throw LANError.notDelivered }
        var fields: [String: Any] = ["text": text]
        if !files.isEmpty { fields["attachmentIds"] = files }
        if let skill { fields["skillId"] = skill }
        if let model {
            fields["model"] = model.model
            fields["effort"] = model.effort
        }
        return fields
    }
}

struct Receipt: Decodable {
    let status: String
    let op: String?
    let threadId: String?

    func outcome(_ operation: Operation) -> String {
        guard operation.op == op, threadId == operation.scope.thread,
              ["accepted", "failed", "pending"].contains(status) else { return "unknown" }
        return status
    }
}
