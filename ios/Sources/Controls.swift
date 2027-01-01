import Foundation
struct Catalog: Decodable { let threads: [Chat]; let canCreateThreads: Bool? }

struct Usage: Decodable {
    struct Window: Decodable {
        let remainingPercent: Double
        let windowDurationMins: Int?
        let resetsAt: Double?
    }
    let primary, secondary: Window?
    let stale: Bool?
}

struct ModelCatalog: Decodable {
    struct Option: Decodable, Identifiable {
        struct Tier: Decodable { let id: String }
        let model: String
        let displayName, defaultEffort: String?
        let efforts: [String]
        let serviceTiers: [Tier]?
        var id: String { model }
        var priority: Bool { serviceTiers?.contains { $0.id == "priority" } == true }

        var name: String {
            let label = displayName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let value = label.isEmpty || label == "null" ? model : label
            return value == "auto" ? "自动" : ModelChoice.name(value)
        }

        func initial(preferred: String?) -> String? {
            if let preferred, !preferred.isEmpty, efforts.contains(preferred) { return preferred }
            if let value = defaultEffort, !value.isEmpty, efforts.contains(value) { return value }
            return efforts.first { !$0.isEmpty }
        }

        // Keep server order. Ultra replaces Max unless Max is currently
        // selected. Persistent has a separate long-press control on nextTurn.
        func sliderLevels(current: String, nextTurn: Bool) -> [String] {
            let hideMax = efforts.contains("ultra") && current != "max"
            return efforts.filter { !$0.isEmpty && !(nextTurn && $0 == "persistent") && !(hideMax && $0 == "max") }
        }
    }
    let models: [Option]
    let modelSelectionMode: String?
    let current: ModelChoice?
}

struct ModelChoice: Decodable, Equatable {
    let model, effort: String
    let serviceTier: String?

    static func name(_ value: String) -> String {
        var id = value
        if id.lowercased().hasPrefix("gpt-") { id = "GPT-" + id.dropFirst(4) }
        if let family = id.split(separator: "-").last?.lowercased(),
           ["sol", "astra", "luna", "terra"].contains(family), id.count > family.count {
            id = String(id.dropLast(family.count + 1)) + " " + family.capitalized
        }
        return id
    }

    static func level(_ effort: String) -> String {
        ["none": "无", "minimal": "极低", "low": "轻度", "medium": "中", "high": "高",
         "xhigh": "极高", "max": "Max", "ultra": "Ultra", "persistent": "Persistent"][effort] ?? effort
    }
}

struct Skill: Decodable, Identifiable {
    let id, name: String
    let description: String?
}

struct FileRef: Decodable, Identifiable, Equatable {
    let id, name, kind: String
    let path, label, diff: String?
}

struct LocalFile: Identifiable {
    let id = UUID()
    let name: String
    let data: Data
    static let limit = 32 * 1024 * 1024

    init(_ name: String, data: Data) throws {
        guard !data.isEmpty, data.count <= Self.limit else { throw LANError.attachmentLimit }
        self.name = name
        self.data = data
    }
}

// Desktop request IDs may be JSON numbers. Converting a number to a string
// would make the bridge reject the reply or target a different request.
enum RequestID: Decodable, Hashable {
    case number(Int), string(String)
    init(from decoder: Decoder) throws {
        let value = try decoder.singleValueContainer()
        if let id = try? value.decode(Int.self) { self = .number(id) }
        else { self = .string(try value.decode(String.self)) }
    }
    var raw: Any {
        switch self { case .number(let id): return id; case .string(let id): return id }
    }
}

struct QuestionRequest: Decodable, Identifiable, Equatable {
    struct Field: Decodable, Identifiable, Hashable {
        struct Option: Decodable, Hashable { let label: String; let description: String? }
        let id, title: String
        let header, placeholder: String?
        let options: [Option]?
        let isOther, isSecret: Bool?
        var canType: Bool { options?.isEmpty != false || isOther == true }
    }
    let id: RequestID
    let turnId: String
    let questions: [Field]
    let readOnly, submitting: Bool?

    func reply(_ values: [String: String]) -> [String: Any]? {
        guard !questions.isEmpty, submitting != true, readOnly != true else { return nil }
        var answers = [String: [String: [String]]]()
        for field in questions {
            guard let answer = values[field.id], !answer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  answer.utf16.count <= 16_000, answers[field.id] == nil,
                  field.canType || field.options?.contains(where: { $0.label == answer }) == true else { return nil }
            answers[field.id] = ["answers": [answer]]
        }
        return ["requestId": id.raw, "answers": answers]
    }
}

// View-local only. A preselected option is never a submission.
struct QuestionDraft {
    typealias Field = QuestionRequest.Field
    private(set) var choices = [String: Int]()
    private(set) var values = [String: String]()

    init(_ request: QuestionRequest) {
        guard request.readOnly != true, request.submitting != true else { return }
        for field in request.questions where field.isSecret != true {
            choose(0, for: field)
        }
    }

    mutating func choose(_ index: Int, for field: Field) {
        guard let options = field.options, options.indices.contains(index) else { return }
        choices[field.id] = index
        values[field.id] = options[index].label
    }

    mutating func edit(_ value: String, for field: Field) {
        guard field.canType else { return }
        choices[field.id] = nil
        values[field.id] = value
    }

    mutating func clearSecrets(_ request: QuestionRequest) {
        for field in request.questions where field.isSecret == true {
            choices[field.id] = nil
            values[field.id] = nil
        }
    }
}

struct Approval: Decodable, Identifiable, Equatable {
    struct Change: Decodable, Equatable { let path, diff: String? }
    let id: RequestID
    let turnId, kind: String
    let decisions: [String]
    let command, cwd, reason: String?
    let changes: [Change]?
    let submitting: Bool?
}
