import Cocoa
import ApplicationServices

// One request and one response per line. No page contents or AX references
// survive a request. Only an anchor's input index can leave the body reader.
private struct Request: Decodable {
    let title: String
    let anchors: [String]
}
private struct Marker: Encodable {
    var anchor: Int?
    var label: String?
}
private enum ScanError: Error { case incomplete }

private func attribute(_ element: AXUIElement, _ key: String) -> AnyObject? {
    var result: CFTypeRef?
    guard AXUIElementCopyAttributeValue(element, key as CFString, &result) == .success else { return nil }
    return result
}

private func text(_ element: AXUIElement, _ key: String) -> String {
    attribute(element, key) as? String ?? ""
}

private func focusedWindow(_ ax: AXUIElement) -> AXUIElement? {
    guard let value = attribute(ax, "AXFocusedWindow"), CFGetTypeID(value) == AXUIElementGetTypeID()
        else { return nil }
    return (value as! AXUIElement)
}

private struct Node {
    let element: AXUIElement
    let role: String
    let classes: [String]
    let children: [AXUIElement]

    // Fetch structure in a single round trip. In particular, do not request
    // AXValue or AXTitle while looking for the transcript in the window.
    private static let keys = ["AXRole", "AXDOMClassList", "AXChildren"] as CFArray
    init(_ element: AXUIElement) throws {
        var values: CFArray?
        guard AXUIElementCopyMultipleAttributeValues(element, Self.keys, [], &values) == .success,
              let fields = values as? [Any], fields.count == 3, let role = fields[0] as? String
            else { throw ScanError.incomplete }
        self.element = element
        self.role = role
        classes = fields[1] as? [String] ?? []
        children = fields[2] as? [AXUIElement] ?? []
    }
}

private func activityLabel(_ header: Node) throws -> String? {
    let controls = try header.children.map(Node.init)
    let buttons = controls.filter { $0.role == "AXButton" }
    guard buttons.count == 1, let button = buttons.first,
          button.classes.contains("absolute"), button.classes.contains("inset-0"),
          controls.contains(where: { $0.role == "AXGroup" && $0.classes.contains("truncate")
              && $0.classes.contains("text-size-chat") && $0.classes.contains("pointer-events-none") })
        else { return nil }
    let title = text(button.element, "AXTitle")
    let label = (title.isEmpty ? text(button.element, "AXDescription") : title)
        .trimmingCharacters(in: .whitespacesAndNewlines)
    guard !label.isEmpty, label.utf16.count <= 160,
          label.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
    return label
}

private func readActivity(_ request: Request) throws -> [Marker] {
    guard !request.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
          (1...48).contains(request.anchors.count),
          request.anchors.reduce(0, { $0 + $1.utf16.count }) <= 32768 else { return [] }
    var indices = [String: Int]()
    for (index, anchor) in request.anchors.enumerated() where (8...800).contains(anchor.utf16.count) {
        indices[anchor] = indices[anchor] == nil ? index : -1
    }
    guard indices.values.contains(where: { $0 >= 0 }), AXIsProcessTrusted() else { return [] }
    let apps = NSRunningApplication.runningApplications(withBundleIdentifier: "com.openai.codex")
    guard apps.count == 1, let app = apps.first, !app.isHidden else { return [] }
    let ax = AXUIElementCreateApplication(app.processIdentifier)
    AXUIElementSetMessagingTimeout(ax, 0.2)
    guard let window = focusedWindow(ax) else { return [] }

    let deadline = ProcessInfo.processInfo.systemUptime + 1.5
    var remaining = 6000
    func node(_ element: AXUIElement, _ depth: Int) throws -> Node {
        remaining -= 1
        guard depth < 60, remaining >= 0, ProcessInfo.processInfo.systemUptime < deadline
            else { throw ScanError.incomplete }
        return try Node(element)
    }

    var page: AXUIElement?, transcript: Node?
    func locate(_ element: AXUIElement, _ depth: Int, _ inside: Bool) throws {
        let item = try node(element, depth)
        if item.role == "AXWebArea" {
            guard !inside, text(element, "AXTitle") == request.title else { return }
            guard page == nil else { throw ScanError.incomplete }
            page = element
        } else if inside && item.classes.contains("electron:transcript-description-color") {
            guard item.role == "AXGroup", transcript == nil else { throw ScanError.incomplete }
            transcript = item
            return
        } else if !["AXWindow", "AXScrollArea", "AXGroup"].contains(item.role) {
            return
        }
        for child in item.children { try locate(child, depth + 1, inside || item.role == "AXWebArea") }
    }
    try locate(window, 0, false)
    guard let page, let transcript, let last = transcript.children.last else { return [] }

    var markers = [Marker](), seen = Set<Int>(), repeated = Set<Int>()
    func visit(_ element: AXUIElement, _ depth: Int, _ user: Bool, _ activity: Bool) throws {
        let item = try node(element, depth)
        guard item.role == "AXGroup" else { return }
        if !user && item.classes.contains("group/activity-header") {
            if let label = try activityLabel(item) { markers.append(Marker(label: label)) }
            return
        }
        if !activity && item.classes.contains("markdown-prose-text")
            && item.classes.contains(where: { $0.hasPrefix("Paragraph-") }) {
            for child in item.children where text(child, "AXRole") == "AXStaticText" {
                guard let index = indices[text(child, "AXValue")], index >= 0 else { continue }
                if !seen.insert(index).inserted { repeated.insert(index) }
                markers.append(Marker(anchor: index))
            }
            return
        }
        // Electron flattens the virtualized transcript. Body paragraphs and
        // activity headers can be peers, or wrapped in a bubble / activity row.
        let bubble = user || item.classes.contains("bg-user-message")
        let row = activity || item.classes.contains("outline-none")
        guard depth == 0 || ((bubble || row) && depth < 5) else { return }
        for child in item.children { try visit(child, depth + 1, bubble, row) }
    }
    try visit(last, 0, false, false)
    guard let current = focusedWindow(ax), CFEqual(current, window),
          text(page, "AXTitle") == request.title, !app.isHidden,
          let owner = attribute(transcript.element, "AXWindow"), CFEqual(owner, window),
          let tail = try Node(transcript.element).children.last, CFEqual(tail, last) else { return [] }

    // Several turns can share one container. Never include captions preceding
    // the first unambiguous match from the requested turn.
    markers.removeAll { $0.anchor.map(repeated.contains) ?? false }
    guard let start = markers.firstIndex(where: { $0.anchor != nil }) else { return [] }
    return Array(markers[start...])
}

while let line = readLine() {
    autoreleasepool {
        guard line.utf8.count <= 262144,
              let request = try? JSONDecoder().decode(Request.self, from: Data(line.utf8)),
              let markers = try? readActivity(request),
              let result = try? JSONEncoder().encode(markers) else { print("[]"); return }
        print(String(decoding: result, as: UTF8.self))
    }
    fflush(stdout)
}
