import Cocoa
import ApplicationServices

// Use an already visible question card for an explicit phone reply. The
// separate dismissal mode receives no answers and runs only after a matching
// tool receipt. Neither mode activates a window or navigates to a chat.
struct Field: Decodable {
    let title: String
    let options: [String]
}
struct Receipt: Decodable {
    let thread: String
    let item: String
    let questions: [Field]
    let title: String?
    let answer: String?
}

func attr(_ n: AXUIElement, _ key: String) -> AnyObject? {
    var value: CFTypeRef?
    guard AXUIElementCopyAttributeValue(n, key as CFString, &value) == .success else { return nil }
    return value
}
func str(_ n: AXUIElement, _ key: String) -> String { attr(n,key) as? String ?? "" }
func role(_ n: AXUIElement) -> String { str(n,"AXRole") }
func children(_ n: AXUIElement) -> [AXUIElement] { attr(n,"AXChildren") as? [AXUIElement] ?? [] }
func named(_ n: AXUIElement) -> String {
    let title = str(n,"AXTitle")
    return title.isEmpty ? str(n,"AXDescription") : title
}
func exactText(_ n: AXUIElement, _ title: String, _ depth: Int = 0) -> Bool {
    if role(n) == "AXStaticText" { return str(n,"AXValue") == title }
    return depth < 4 && children(n).contains { exactText($0,title,depth+1) }
}
struct Form {
    let dismiss: AXUIElement
    let send: AXUIElement
    let edit: AXUIElement
    let radios: [AXUIElement]
}
func enabled(_ element: AXUIElement) -> Bool { attr(element,"AXEnabled") as? Bool == true }
func form(_ group: AXUIElement, _ receipt: Receipt) -> Form? {
    let controls = children(group)
    let buttons = controls.filter { role($0) == "AXButton" }
    let dismiss = buttons.filter { ["忽略","Dismiss"].contains(named($0)) }
    let send = buttons.filter { ["发送","Send","Submit"].contains(named($0)) }
    guard dismiss.count == 1, send.count == 1,
          attr(dismiss[0],"AXEnabled") as? Bool == true,
          buttons.contains(where: { ["跳过","Skip"].contains(named($0)) }) else { return nil }
    let edits = controls.filter { role($0) == "AXTextArea" }
    guard edits.count == 1 else { return nil }
    let groups = controls.filter { role($0) == "AXRadioGroup" }
    let labels = groups.flatMap(children).filter { role($0) == "AXRadioButton" }.map(named)
    guard receipt.questions.contains(where: { field in
        !field.title.isEmpty && (field.options.isEmpty ? groups.isEmpty : groups.count == 1)
            && field.options == labels && controls.contains { exactText($0,field.title) }
    }) else { return nil }
    return Form(dismiss:dismiss[0], send:send[0], edit:edits[0],
                radios:groups.flatMap(children).filter { role($0) == "AXRadioButton" })
}

func frameOf(_ node: AXUIElement) -> CGRect? {
    guard let frame = attr(node,"AXFrame"), CFGetTypeID(frame) == AXValueGetTypeID() else { return nil }
    var rect = CGRect.zero
    return AXValueGetValue(frame as! AXValue,.cgRect,&rect) ? rect : nil
}
// This Electron build reports a paint-only overlay for the entire web view.
// Allow only that exact empty layer, with one unique underlying control.
func paintLayer(_ hit: AXUIElement, _ button: AXUIElement, _ point: CGPoint) -> Bool {
    guard role(hit) == "AXGroup", children(hit).isEmpty,
          let classes = attr(hit,"AXDOMClassList") as? [String],
          Set(classes) == ["pointer-events-none","fixed","inset-0","[contain:paint]"],
          let window = attr(button,"AXWindow"), let other = attr(hit,"AXWindow"), CFEqual(window,other)
          else { return false }
    var matches = 0, found = false, visited = 0
    func walk(_ node: AXUIElement, _ depth: Int) {
        visited += 1
        if visited > 10000 || depth > 80 { matches = 2; return }
        if matches > 1 { return }
        if let frame = frameOf(node), !frame.isEmpty && !frame.contains(point) { return }
        if ["AXButton","AXRadioButton","AXLink","AXTextArea","AXTextField","AXPopUpButton",
            "AXMenuItem","AXCheckBox","AXSheet","AXDialog"].contains(role(node)) {
            if frameOf(node)?.isEmpty == true { return }
            matches += 1
            if CFEqual(node,button) { found = true }
            return
        }
        for child in children(node) { walk(child,depth+1) }
    }
    walk(window as! AXUIElement,0)
    return found && matches == 1
}
// Never use fixed coordinates, activate an app or send a keystroke.
func press(_ button: AXUIElement, _ app: NSRunningApplication) -> Bool {
    var actions: CFArray?
    guard AXUIElementCopyActionNames(button,&actions) == .success else { return false }
    if (actions as? [String] ?? []).contains("AXPress") {
        return AXUIElementPerformAction(button,kAXPressAction as CFString) == .success
    }
    guard app.isActive, CGPreflightPostEventAccess(), let frame = attr(button,"AXFrame"),
          CFGetTypeID(frame) == AXValueGetTypeID() else { return false }
    var rect = CGRect.zero
    guard AXValueGetValue(frame as! AXValue,.cgRect,&rect),
          (12...1200).contains(rect.width), (12...160).contains(rect.height) else { return false }
    let point = CGPoint(x:rect.midX,y:rect.midY)
    // Electron can ignore mouse events addressed directly to the process.
    // For a routed click require the same frontmost, unobscured window twice,
    // including floating windows, and a stable cursor with no modifiers.
    func frontWindow() -> CGWindowID? {
        let windows = CGWindowListCopyWindowInfo([.optionOnScreenOnly,.excludeDesktopElements],
            kCGNullWindowID) as? [[String:Any]] ?? []
        guard let top = windows.first(where: { row in
            guard let bounds = row[kCGWindowBounds as String] as? NSDictionary,
                  let box = CGRect(dictionaryRepresentation:bounds) else { return false }
            guard box.contains(point), (row[kCGWindowAlpha as String] as? Double ?? 1) > 0 else { return false }
            // Dock's layer-20 tracking region can cover the entire screen.
            // A real Dock icon will still fail both system AX hit tests.
            if row[kCGWindowLayer as String] as? Int == 20,
               let pid = row[kCGWindowOwnerPID as String] as? pid_t,
               NSRunningApplication(processIdentifier:pid)?.bundleIdentifier == "com.apple.dock" {
                return false
            }
            return true
        }), top[kCGWindowOwnerPID as String] as? pid_t == app.processIdentifier,
            top[kCGWindowLayer as String] as? Int == 0 else { return nil }
        return top[kCGWindowNumber as String] as? CGWindowID
    }
    let ax = AXUIElementCreateApplication(app.processIdentifier)
    guard let owner = attr(button,"AXWindow"), let number = frontWindow(),
          let cursor = CGEvent(source:nil)?.location else { return false }
    let system = AXUIElementCreateSystemWide()
    var hit: AXUIElement?
    guard let down = CGEvent(mouseEventSource:nil,mouseType:.leftMouseDown,mouseCursorPosition:point,mouseButton:.left),
          let up = CGEvent(mouseEventSource:nil,mouseType:.leftMouseUp,mouseCursorPosition:point,mouseButton:.left),
          !CGEventSource.buttonState(.combinedSessionState,button:.left),
          AXUIElementCopyElementAtPosition(system,Float(point.x),Float(point.y),&hit) == .success,
          let hit, app.isActive else { return false }
    // A label can be the hit target. Accept only descendants of this same
    // control. Do not follow through another button or a different window.
    var element = hit
    if !CFEqual(hit,button), paintLayer(hit,button,point) { element = button }
    for _ in 0..<5 {
        if CFEqual(element,button) { break }
        guard ["AXImage","AXStaticText","AXGroup"].contains(role(element)),
              let parent = attr(element,"AXParent") else { return false }
        element = parent as! AXUIElement
    }
    var elementForCheck: AXUIElement?
    guard CFEqual(element,button), enabled(button), app.isActive,
          frameOf(button) == rect, !CGEventSource.buttonState(.combinedSessionState,button:.left),
          AXUIElementCopyElementAtPosition(system,Float(point.x),Float(point.y),&elementForCheck) == .success,
          let checked = elementForCheck, CFEqual(hit,checked),
          sameWindow(button,owner as! AXUIElement,ax), frontWindow() == number, app.isActive,
          CGEvent(source:nil)?.location == cursor,
          !CGEventSource.buttonState(.combinedSessionState,button:.right),
          CGEventSource.flagsState(.combinedSessionState).intersection(
              [.maskControl,.maskAlternate,.maskCommand,.maskShift]).isEmpty else { return false }
    for event in [down,up] {
        event.flags = []
        event.setIntegerValueField(.mouseEventClickState,value:1)
    }
    down.post(tap:.cghidEventTap)
    up.post(tap:.cghidEventTap)
    Thread.sleep(forTimeInterval:0.06)
    if app.isActive, CGEvent(source:nil)?.location == point,
       !CGEventSource.buttonState(.combinedSessionState,button:.left) {
        CGWarpMouseCursorPosition(cursor)
    }
    return true
}

func sameWindow(_ element: AXUIElement, _ win: AXUIElement, _ ax: AXUIElement) -> Bool {
    guard let owner = attr(element,"AXWindow"), let current = attr(ax,"AXFocusedWindow")
        else { return false }
    return CFEqual(owner,win) && CFEqual(current,win)
}
func exactPage(_ group: AXUIElement, _ title: String) -> Bool {
    var node = group
    for _ in 0..<32 {
        if role(node) == "AXWebArea" { return !title.isEmpty && str(node,"AXTitle") == title }
        guard let parent = attr(node,"AXParent") else { return false }
        node = parent as! AXUIElement
    }
    return false
}
func selected(_ radio: AXUIElement) -> Bool {
    if let value = attr(radio,"AXValue") as? NSNumber { return value.boolValue }
    return ["1","true","on"].contains(str(radio,"AXValue").lowercased())
        || attr(radio,"AXSelected") as? Bool == true
        || (attr(radio,"AXDOMClassList") as? [String] ?? []).contains("bg-text/5")
}
func submit(_ group: AXUIElement, _ initial: Form, _ receipt: Receipt,
            _ win: AXUIElement, _ ax: AXUIElement, _ app: NSRunningApplication) -> String {
    guard let answer = receipt.answer, !answer.isEmpty, let title = receipt.title,
          receipt.questions.count == 1, exactPage(group,title),
          !enabled(initial.send), !initial.radios.contains(where:selected),
          sameWindow(initial.edit,win,ax), app.isActive else { return "no-match" }
    let matches = initial.radios.filter { named($0) == answer }
    if matches.count == 1 {
        guard enabled(matches[0]), sameWindow(matches[0],win,ax) else { return "no-match" }
        guard press(matches[0],app) else { return "unavailable" }
    } else {
        // Do not paste or synthesize keystrokes into an arbitrary focused field.
        var settable: DarwinBoolean = false
        guard matches.isEmpty, enabled(initial.edit), !answer.contains("\r"),
              AXUIElementIsAttributeSettable(initial.edit,kAXValueAttribute as CFString,&settable) == .success,
              settable.boolValue else { return "unavailable" }
        guard AXUIElementSetAttributeValue(initial.edit,kAXValueAttribute as CFString,answer as CFString) == .success
            else { return "unknown" }
    }
    // From this point on never request a fallback. Selection may itself have
    // submitted on another version. Re-resolve the card after React updates.
    for _ in 0..<12 {
        Thread.sleep(forTimeInterval:0.08)
        guard app.isActive, sameWindow(group,win,ax), exactPage(group,title),
              let current = form(group,receipt) else { return "unknown" }
        if !enabled(current.send) { continue }
        guard let value = attr(current.edit,"AXValue") as? String else { return "unknown" }
        let choices = current.radios.filter(selected).map(named)
        if matches.isEmpty {
            guard choices.isEmpty, value == answer || value == answer + "\n" else { return "unknown" }
        } else {
            guard choices == [answer], value.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty else { continue }
        }
        guard sameWindow(current.send,win,ax), app.isActive,
              press(current.send,app) else { return "unknown" }
        for _ in 0..<12 {
            Thread.sleep(forTimeInterval:0.1)
            if form(group,receipt) == nil { return "submitted" }
        }
        return "unknown"
    }
    return "unknown"
}

func run() -> String {
    guard CommandLine.arguments.count == 2,
          ["--submit","--dismiss"].contains(CommandLine.arguments[1]) else { return "invalid" }
    guard AXIsProcessTrusted() else { return "unavailable" }
    guard let receipt = try? JSONDecoder().decode(Receipt.self,from:FileHandle.standardInput.readDataToEndOfFile()),
          UUID(uuidString:receipt.thread) != nil, receipt.item.hasPrefix("call_"), receipt.item.count >= 12,
          !receipt.questions.isEmpty else { return "invalid" }
    let applications = NSRunningApplication.runningApplications(withBundleIdentifier:"com.openai.codex")
    guard applications.count == 1, let app = applications.first else { return "hidden" }
    // A brief loss of focus during handoff should not immediately turn a
    // native answer into a delegation. Never bring a window to the front.
    if CommandLine.arguments.last == "--submit" && !app.isHidden {
        for _ in 0..<12 {
            if app.isActive || app.isHidden { break }
            RunLoop.current.run(until: Date(timeIntervalSinceNow:0.1))
        }
    }
    guard app.isActive, !app.isHidden else { return "hidden" }
    let ax = AXUIElementCreateApplication(app.processIdentifier)
    AXUIElementSetMessagingTimeout(ax,0.45)
    guard let window = attr(ax,"AXFocusedWindow") else { return "hidden" }
    let win = window as! AXUIElement
    let threadURL = "app://-/local/" + receipt.thread
    var visited = 0
    var targetLink = false, targetItem = false, complete = true, matchingPage = false
    var candidates = [AXUIElement]()
    func walk(_ element: AXUIElement, _ depth: Int) {
        visited += 1
        if visited > 10000 || depth > 80 { complete = false;return }
        let type = role(element)
        switch type {
        case "AXWebArea":
            if let title = receipt.title, !title.isEmpty {
                guard str(element,"AXTitle") == title else { return }
                matchingPage = true
            }
        case "AXLink":
            if let url = attr(element,"AXURL") as? URL, url.absoluteString == threadURL { targetLink = true }
        case "AXStaticText":
            if str(element,"AXValue") == receipt.item { targetItem = true }
        case "AXButton":
            if ["忽略","Dismiss"].contains(named(element)), let parent = attr(element,"AXParent") {
                let group = parent as! AXUIElement
                if form(group,receipt) != nil { candidates.append(group) }
            }
        default: break
        }
        for child in children(element) { walk(child,depth+1) }
    }
    walk(win,0)
    if let title = receipt.title, !title.isEmpty, !matchingPage { return "changed-window" }
    guard complete, candidates.count == 1,
          let card = form(candidates[0],receipt), let draft = attr(card.edit,"AXValue") as? String,
          draft.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty,
          attr(card.edit,"AXFocused") as? Bool != true else { return "no-match" }
    guard app.isActive, sameWindow(card.dismiss,win,ax) else { return "changed-window" }
    // An unanswered question has no exposed call ID in the composer. Verify
    // the owning WebArea title as well as the exact live question and options.
    if CommandLine.arguments.last == "--submit" {
        return submit(candidates[0],card,receipt,win,ax,app)
    }
    // The fallback delegation does expose the thread link and exact call ID.
    guard targetLink, targetItem, receipt.title.map({ exactPage(candidates[0],$0) }) ?? true, !enabled(card.send),
          !card.radios.contains(where:selected) else { return "no-match" }
    guard CommandLine.arguments.last == "--dismiss", receipt.answer == nil else { return "invalid" }
    guard press(card.dismiss,app) else { return "unavailable" }
    for _ in 0..<8 {
        Thread.sleep(forTimeInterval:0.15)
        if form(candidates[0],receipt) == nil { return "dismissed" }
    }
    return "unchanged"
}
print(run())
