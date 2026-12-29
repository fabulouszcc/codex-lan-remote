import Cocoa
import ApplicationServices
import ScreenCaptureKit
import Vision

// Desktop marks composer predictions aria-hidden. Only inspect the empty,
// verified placeholder of the selected conversation. No navigation, keystrokes,
// screenshots on disk, launching apps, prompting for permission or remote OCR.
private struct Request: Decodable {
    let title: String
    let anchors: [String]
}
private func finish(_ value: String? = nil) -> Never {
    let reply = value.map { ["text": $0] } ?? [:]
    let data = try? JSONEncoder().encode(reply)
    print(data.map { String(decoding: $0, as: UTF8.self) } ?? "{}")
    fflush(stdout)
    exit(0)
}

private func attr(_ element: AXUIElement, _ key: String) -> AnyObject? {
    var result: CFTypeRef?
    guard AXUIElementCopyAttributeValue(element, key as CFString, &result) == .success else { return nil }
    return result
}
private func focused(_ ax: AXUIElement) -> AXUIElement? {
    guard let value = attr(ax,"AXFocusedWindow"), CFGetTypeID(value) == AXUIElementGetTypeID() else { return nil }
    return (value as! AXUIElement)
}
private func frame(_ el: AXUIElement) -> CGRect? {
    guard let v = attr(el,"AXFrame"), CFGetTypeID(v) == AXValueGetTypeID() else { return nil }
    var r = CGRect.zero
    return AXValueGetValue(v as! AXValue,.cgRect,&r) ? r : nil
}
private struct Node {
    let element: AXUIElement
    let role: String
    let classes: [String]
    let children: [AXUIElement]
    private static let keys = ["AXRole","AXDOMClassList","AXChildren"] as CFArray
    init?(_ element: AXUIElement) {
        var values: CFArray?
        guard AXUIElementCopyMultipleAttributeValues(element,Self.keys,[],&values) == .success,
              let fields = values as? [Any], fields.count == 3, let role = fields[0] as? String else { return nil }
        self.element = element
        self.role = role
        classes = fields[1] as? [String] ?? []
        children = fields[2] as? [AXUIElement] ?? []
    }
}

// AXNumberOfCharacters includes Electron's empty paragraph separator. Require
// both the placeholder DOM class and that exact empty state, never use AXValue
// of an editor as a source of text.
private func emptyPlaceholder(_ el: AXUIElement) -> AXUIElement? {
    guard let n = Node(el), n.role == "AXTextArea", n.classes.contains("ProseMirror"),
          n.children.count == 1, let p = Node(n.children[0]), p.role == "AXGroup",
          p.classes.contains("placeholder"), p.classes.contains("before:composer-placeholder"),
          p.children.isEmpty, let count = attr(el,"AXNumberOfCharacters") as? Int,
          (0...1).contains(count), let v = attr(el,"AXValue") as? String,
          ["","\n","\r"].contains(v) else { return nil }
    return p.element
}
private func normalized(_ s: String) -> String {
    s.filter { !$0.isWhitespace && $0 != "\u{200b}" }
}
private struct Target {
    let page, transcript, tail, editor, placeholder: AXUIElement
    let bounds: CGRect
}
private func findTarget(_ window: AXUIElement, _ request: Request) -> Target? {
    let deadline = ProcessInfo.processInfo.systemUptime + 2
    var left = 5000
    func read(_ el: AXUIElement, _ depth: Int) -> Node? {
        left -= 1
        guard left > 0, depth < 65, ProcessInfo.processInfo.systemUptime < deadline else { return nil }
        return Node(el)
    }
    var pages = [AXUIElement](), transcripts = [Node](), editors = [AXUIElement]()
    func walk(_ el: AXUIElement, _ depth: Int, _ inside: Bool) {
        guard let n = read(el,depth) else { return }
        if n.role == "AXWebArea" {
            guard !inside, attr(el,"AXTitle") as? String == request.title else { return }
            pages.append(el)
        } else if inside && n.classes.contains("electron:transcript-description-color") {
            transcripts.append(n)
            return
        } else if inside && n.role == "AXTextArea" && n.classes.contains("ProseMirror") {
            editors.append(el)
            return
        } else if !["AXWindow","AXScrollArea","AXGroup","AXSplitGroup"].contains(n.role) { return }
        for child in n.children { walk(child,depth+1,inside || n.role == "AXWebArea") }
    }
    walk(window,0,false)
    guard pages.count == 1, transcripts.count == 1, editors.count == 1,
          let last = transcripts[0].children.last, let placeholder = emptyPlaceholder(editors[0]),
          let box = frame(placeholder), let edit = frame(editors[0]), edit.contains(box),
          (120...2300).contains(box.width), (12...165).contains(box.height) else { return nil }

    // Only use static text under the last transcript container for identity.
    // Tool output, user bubbles and sidebars cannot validate a prediction.
    let anchors = request.anchors.map(normalized).filter { (8...800).contains($0.utf16.count) }
    var fragments = [String](), size = 0
    func visit(_ el: AXUIElement, _ depth: Int, _ prose: Bool) {
        guard depth < 20, size < 24000, let n = read(el,depth) else { return }
        if n.role == "AXStaticText" && prose {
            if let s = attr(el,"AXValue") as? String, s.utf16.count <= 4096 {
                fragments.append(normalized(s))
                size += s.utf16.count
            }
            return
        }
        // The virtualized transcript root can itself be focusable. Still
        // exclude nested tool rows and require a markdown prose ancestor.
        guard ["AXGroup","AXHeading","AXLink","AXList","AXListItem"].contains(n.role),
              !n.classes.contains("bg-user-message"), !n.classes.contains("group/activity-header"),
              depth == 0 || !n.classes.contains("outline-none") else { return }
        let body = prose || n.classes.contains("markdown-prose-text")
        for child in n.children.reversed() { visit(child,depth+1,body) }
    }
    visit(last,0,false)
    let body = fragments.reversed().joined()
    var cursor = body.startIndex, seen = Set<String>()
    for part in anchors {
        if seen.contains(part) { continue }
        guard let match = body.range(of:part,range:cursor..<body.endIndex) else { continue }
        cursor = match.upperBound
        seen.insert(part)
        if seen.count >= 2 { break }
    }
    guard seen.count >= 2, left > 0, ProcessInfo.processInfo.systemUptime < deadline else { return nil }
    return Target(page:pages[0],transcript:transcripts[0].element,tail:last,
                  editor:editors[0],placeholder:placeholder,bounds:box)
}

private struct TextRun {
    let box: CGRect
    let text: String
}

// Vision can return separate observations for prose and the smaller Tab
// key hint on its right. Group observations by baseline before checking the
// left edge of each physical line, then remove only a terminal key hint.
private func predictionLines(_ runs: [TextRun]) -> String? {
    guard (1...24).contains(runs.count) else { return nil }
    var lines = [[TextRun]]()
    for run in runs.sorted(by: { $0.box.midY > $1.box.midY }) {
        guard !run.box.isEmpty, run.box.maxX < 0.998 else { return nil }
        if let first = lines.last?.first,
           abs(first.box.midY - run.box.midY) <= max(first.box.height, run.box.height) * 0.5 {
            lines[lines.count - 1].append(run)
        } else {
            lines.append([run])
        }
    }
    let hint = #"(?:按\s*(?:Tab|空\s*格)\s*[键鍵]?\s*接\s*受|(?:Press\s+)?(?:Tab|Space)\s+to\s+accept)$"#
    var result = [String]()
    for (index, line) in lines.enumerated() {
        let ordered = line.sorted { $0.box.minX < $1.box.minX }
        var text = ordered.map(\.text).joined(separator:" ").trimmingCharacters(in:.whitespaces)
        if index == lines.count - 1, let suffix = text.range(of:hint,options:[.regularExpression,.caseInsensitive]) {
            text = String(text[..<suffix.lowerBound]).trimmingCharacters(in:.whitespaces)
            if text.isEmpty { continue }
        }
        guard let first = ordered.first, first.box.minX < 0.08, !text.isEmpty else { return nil }
        result.append(text)
    }
    guard (1...6).contains(result.count) else { return nil }
    return result.joined(separator:"\n")
}

private func recognize(_ image: CGImage) throws -> String? {
    let read = VNRecognizeTextRequest()
    read.recognitionLanguages = ["zh-Hans","en-US"]
    read.recognitionLevel = .accurate
    read.usesLanguageCorrection = false
    try VNImageRequestHandler(cgImage:image).perform([read])
    guard let rows = read.results, (1...24).contains(rows.count) else { return nil }
    var runs = [TextRun]()
    for row in rows {
        guard let candidate = row.topCandidates(1).first, candidate.confidence >= 0.75 else { return nil }
        runs.append(TextRun(box:row.boundingBox,text:candidate.string))
    }
    return predictionLines(runs)
}

@available(macOS 14.0, *)
private func check(_ request: Request) {
    guard AXIsProcessTrusted(), CGPreflightScreenCaptureAccess() else { finish() }
    _ = NSApplication.shared
    let apps = NSRunningApplication.runningApplications(withBundleIdentifier:"com.openai.codex")
    guard apps.count == 1, let app = apps.first, !app.isHidden else { finish() }
    let ax = AXUIElementCreateApplication(app.processIdentifier)
    AXUIElementSetMessagingTimeout(ax,0.2)
    guard let window = focused(ax), let win = frame(window), let target = findTarget(window,request),
          win.contains(target.bounds) else { finish() }
    func valid() -> Bool {
        guard !app.isHidden, let now = focused(ax), CFEqual(now,window),
              frame(now) == win, attr(target.page,"AXTitle") as? String == request.title,
              let owner = attr(target.page,"AXWindow"), CFEqual(owner,now),
              let tail = Node(target.transcript)?.children.last, CFEqual(tail,target.tail),
              let p = emptyPlaceholder(target.editor), CFEqual(p,target.placeholder),
              frame(p) == target.bounds else { return false }
        return true
    }
    Task.detached {
        do {
            let list = try await SCShareableContent.excludingDesktopWindows(true,onScreenWindowsOnly:true)
            let candidates = list.windows.filter { $0.owningApplication?.processID == app.processIdentifier &&
                $0.frame == win && $0.windowLayer == 0 }
            guard candidates.count == 1, let match = candidates.first, valid() else { finish() }
            let rect = target.bounds.offsetBy(dx:-win.minX,dy:-win.minY)
            let config = SCStreamConfiguration()
            config.sourceRect = rect
            config.width = Int(rect.width*3)
            config.height = Int(rect.height*3)
            config.showsCursor = false
            config.ignoreShadowsSingleWindow = true
            let filter = SCContentFilter(desktopIndependentWindow:match)
            let img = try await SCScreenshotManager.captureImage(contentFilter:filter,configuration:config)
            guard valid(), let text = try recognize(img), valid() else { finish() }
            finish(text)
        } catch { finish() }
    }
    RunLoop.main.run()
}
if #available(macOS 14.0, *), let line = readLine(), line.utf8.count <= 65536,
   let request = try? JSONDecoder().decode(Request.self,from:Data(line.utf8)),
   !request.title.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty,
   (2...48).contains(request.anchors.count) { check(request) }
finish()
