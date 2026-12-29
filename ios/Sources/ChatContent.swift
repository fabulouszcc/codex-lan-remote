import SwiftUI

struct CodePanel: View {
    let text: String
    let language: String
    @State private var copied = false
    var body: some View {
        VStack(spacing: 8) {
            HStack {
                Text(language).lineLimit(1)
                Spacer()
                Button(copied ? "已复制" : "复制", systemImage: copied ? "checkmark" : "doc.on.doc") {
                    UIPasteboard.general.string = text
                    copied = true
                    Task { try? await Task.sleep(for: .seconds(2)); copied = false }
                }.accessibilityIdentifier("code.copy")
            }.font(.caption).foregroundStyle(LANStyle.muted)
            ScrollView(.horizontal) {
                Text(verbatim: text).font(.system(.footnote, design: .monospaced))
                    .textSelection(.enabled).fixedSize()
            }.frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(12).background(LANStyle.field, in: RoundedRectangle(cornerRadius: 13))
    }
}

private enum MarkdownBlock {
    case paragraph(String), title(Int, String), quote(String), code(String, String), rule
    case table([[String]])

    static func parse(_ value: String) -> [Self] {
        let lines = value.components(separatedBy: "\n")
        var blocks: [Self] = []
        var paragraph = [String]()
        func flush() {
            if !paragraph.isEmpty { blocks.append(.paragraph(paragraph.joined(separator: "\n"))) }
            paragraph.removeAll()
        }
        func cells(_ line: String) -> [String] {
            var parts = line.trimmingCharacters(in: .whitespacesAndNewlines)
            if parts.hasPrefix("|") { parts.removeFirst() }
            if parts.hasSuffix("|") { parts.removeLast() }
            return parts.components(separatedBy: "|").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        }

        var index = 0
        while index < lines.count {
            let line = lines[index]
            index += 1
            let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix("```") || trimmed.hasPrefix("~~~") {
                flush()
                let fence = String(trimmed.prefix(3))
                let language = String(trimmed.dropFirst(3)).trimmingCharacters(in: .whitespaces)
                var code = [String]()
                while index < lines.count {
                    let inner = lines[index]
                    index += 1
                    if inner.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix(fence) { break }
                    code.append(inner)
                }
                blocks.append(.code(language, code.joined(separator: "\n")))
            } else if trimmed.isEmpty { flush() }
            else if ["---", "***", "___"].contains(trimmed) { flush(); blocks.append(.rule) }
            else if let heading = trimmed.wholeMatch(of: #/(#{1,6})\s+(.+)/#) {
                flush()
                blocks.append(.title(heading.1.count, String(heading.2)))
            } else if trimmed.hasPrefix("> ") {
                flush()
                blocks.append(.quote(String(trimmed.dropFirst(2))))
            } else if line.contains("|"), index < lines.count, lines[index].contains("|"),
                      cells(lines[index]).allSatisfy({ $0.wholeMatch(of: #/:?-{2,}:?/#) != nil }) {
                flush()
                index += 1
                var rows = [cells(line)]
                while index < lines.count, lines[index].contains("|") {
                    rows.append(cells(lines[index]))
                    index += 1
                }
                blocks.append(.table(rows))
            } else if let bullet = line.wholeMatch(of: #/(\s*)[-*+]\s+(.+)/#) {
                paragraph.append(String(bullet.1) + "•  " + String(bullet.2))
            } else { paragraph.append(line) }
        }
        flush()
        return blocks
    }
}

struct RichText: View {
    let text: String
    @State private var url: URL?

    private func inline(_ source: String) -> Text {
        let value = try? AttributedString(markdown: source, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace))
        return Text(value ?? AttributedString(source))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 11) {
            ForEach(Array(MarkdownBlock.parse(text).enumerated()), id: \.offset) { _, block in
                switch block {
                case .paragraph(let value): inline(value)
                case .title(let level, let title):
                    inline(title).font(level == 1 ? .title2 : level == 2 ? .title3 : .headline).bold()
                case .code(let language, let value): CodePanel(text: value, language: language)
                case .rule: Divider()
                case .quote(let value):
                    HStack {
                        RoundedRectangle(cornerRadius: 2).fill(LANStyle.border).frame(width: 3)
                        inline(value).foregroundStyle(LANStyle.muted)
                    }.fixedSize(horizontal: false, vertical: true)
                case .table(let rows):
                    ScrollView(.horizontal) {
                        Grid(alignment: .leading, horizontalSpacing: 12, verticalSpacing: 6) {
                            ForEach(rows.indices, id: \.self) { row in
                                GridRow {
                                    ForEach(rows[row].indices, id: \.self) { col in
                                        inline(rows[row][col]).bold(row == 0).frame(maxWidth: 230, alignment: .leading)
                                    }
                                }
                                Divider()
                            }
                        }.font(.footnote).padding(10)
                    }.background(LANStyle.field, in: RoundedRectangle(cornerRadius: 12))
                }
            }
        }
        .font(.callout).lineSpacing(5).textSelection(.enabled)
        .environment(\.openURL, OpenURLAction { target in
            guard let scheme = target.scheme?.lowercased(), ["https", "http"].contains(scheme),
                  target.host != nil, target.user == nil, target.password == nil else { return .discarded }
            url = target
            return .handled
        })
        .sheet(isPresented: Binding(get: { url != nil }, set: { if !$0 { url = nil } })) {
            if let url {
                VStack(alignment: .leading, spacing: 16) {
                    Label("打开外部链接", systemImage: "safari").font(.title3.bold())
                    Text(url.host ?? "").font(.headline)
                    ScrollView {
                        Text(verbatim: url.absoluteString).textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .font(.footnote).foregroundStyle(LANStyle.muted)
                    }
                    HStack {
                        Button("取消") { self.url = nil }.buttonStyle(LANAction(primary: false))
                        Button("打开") { self.url = nil; UIApplication.shared.open(url) }
                            .buttonStyle(LANAction())
                    }
                }.padding(22).presentationDetents([.height(310), .large])
            }
        }
    }
}

struct TurnView: View {
    let turn: Turn
    let api: Gateway
    let thread: String

    private var groups: [[TranscriptItem]] {
        var groups = [[TranscriptItem]]()
        for row in turn.rows {
            if row.type == "tool", let previous = groups.last?.first, previous.type == "tool",
               previous.activityGroup == row.activityGroup, row.desktopLabel == nil,
               previous.category == row.category, previous.category != "agent" {
                groups[groups.count - 1].append(row)
            } else { groups.append([row]) }
        }
        return groups
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(groups.enumerated()), id: \.offset) { _, group in
                if let row = group.first {
                    if row.type == "user" {
                        VStack(alignment: .trailing, spacing: 6) {
                            ForEach(Array((row.quotes ?? []).enumerated()), id: \.offset) { _, quote in
                                Text(quote).lineLimit(4).font(.footnote).foregroundStyle(LANStyle.muted)
                            }
                            files(row)
                            if !row.displayText.isEmpty {
                                Text(verbatim: row.displayText)
                                    .font(.callout).lineSpacing(4).foregroundStyle(LANStyle.prompt)
                                    .textSelection(.enabled)
                                    .padding(.horizontal, 15).padding(.vertical, 10)
                                    .background(LANStyle.bubble, in: RoundedRectangle(cornerRadius: 20))
                            }
                        }.padding(.leading, 34).padding(.vertical, 5)
                            .frame(maxWidth: .infinity, alignment: .trailing)
                    } else if row.type == "message" {
                        if !row.displayText.isEmpty { RichText(text: row.displayText).padding(.vertical, 4) }
                        files(row)
                    } else if row.type == "tool" {
                        ToolSummary(rows: group, api: api, thread: thread)
                    }
                }
            }
            if let reason = turn.failureReason, !reason.isEmpty {
                let labels = ["quota": "额度已用尽", "rateLimit": "请求过于频繁", "contextLimit": "已达到上下文上限"]
                Text(labels[reason] ?? "本轮运行失败").foregroundStyle(.red)
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder private func files(_ row: TranscriptItem) -> some View {
        ForEach(row.files ?? []) { file in ChatFile(ref: file, api: api, thread: thread) }
    }
}

extension TranscriptItem {
    var category: String {
        if toolType == "subAgentActivity" { return "agent" }
        if toolType == "imageView" || toolType == "imageGeneration" { return "image" }
        return "commands"
    }

    var displayText: String {
        var content = (text ?? "").trimmingCharacters(in: .newlines)
        if type == "user", content.hasPrefix("<send_user_message_question_reply>"),
           content.hasSuffix("</send_user_message_question_reply>") {
            let body = content.dropFirst("<send_user_message_question_reply>".count)
                .dropLast("</send_user_message_question_reply>".count)
            if let rows = try? JSONDecoder().decode([[String: String]].self, from: Data(body.utf8)) {
                let replies = rows.compactMap { $0["answer"] }
                if !replies.isEmpty { return replies.joined(separator: "\n") }
            }
        }
        if files?.isEmpty == false {
            if content.hasPrefix("# Files mentioned by the user:") || content.hasPrefix("# Files pasted by the user:"),
               let delimiter = content.range(of: "## My request:") {
                content = String(content[delimiter.upperBound...]).trimmingCharacters(in: .newlines)
            }
            for file in files ?? [] {
                guard let path = file.path, !path.isEmpty else { continue }
                let lines = content.components(separatedBy: "\n")
                content = lines.filter { line in
                    !(line.hasPrefix("<image ") && line.contains("path=\"\(path)\"") && line.hasSuffix(">"))
                }.joined(separator: "\n")
                if file.kind == "image" {
                    content = content.replacing(#/!\[[^\]\n]*\]\(([^)\n]+)\)/#) { match in
                        let target = String(match.1).trimmingCharacters(in: CharacterSet(charactersIn: "<>"))
                        return (target.removingPercentEncoding ?? target) == path ? "" : String(match.0)
                    }
                }
            }
        }
        return content.trimmingCharacters(in: .newlines)
    }
}

private struct ToolSummary: View {
    let rows: [TranscriptItem]
    let api: Gateway
    let thread: String
    @State private var expanded: Bool?

    private var first: TranscriptItem { rows[0] }
    private var images: Bool { first.category == "image" }
    private var title: String {
        if let label = first.desktopLabel { return label }
        if let label = first.activityLabel { return label }
        if images {
            if first.status == "failed" { return "图像处理失败" }
            return (first.toolType == "imageGeneration" ? "已生成 " : "已查看 ") + "\(rows.count) 张图像"
        }
        if let name = first.agentName {
            let state = ["completed": "已完成", "started": "已启动", "interrupted": "已中断", "failed": "失败"]
            return name + " " + (state[first.action ?? ""] ?? first.title ?? "")
        }
        if rows.count == 1 {
            return [first.title, first.actionLabel].compactMap { $0 }.joined(separator: " ")
        }
        return "已使用 \(rows.count) 个工具"
    }
    private var icon: String {
        if images { return "photo.on.rectangle.angled" }
        if first.toolType == "webSearch" { return "globe" }
        if first.toolType == "fileChange" { return "pencil" }
        if first.action == "read" || first.desktopIcon == "book" { return "book" }
        return "terminal"
    }

    var body: some View {
        let open = expanded ?? images
        let details = rows.contains { $0.files?.isEmpty == false || $0.input?.isEmpty == false || $0.output?.isEmpty == false }
        VStack(alignment: .leading, spacing: 5) {
            Button { expanded = !open } label: {
                HStack(spacing: 7) {
                    if first.category == "agent" { Text(["🌸", "🌿", "🌻", "🪻"][abs((first.agentAvatar ?? 0) % 4)]) }
                    else { Image(systemName: icon) }
                    Text(title).multilineTextAlignment(.leading)
                    if details { Image(systemName: open ? "chevron.down" : "chevron.right").font(.caption2) }
                }.font(.subheadline).foregroundStyle(LANStyle.muted).frame(minHeight: 28)
            }.disabled(!details).accessibilityIdentifier(images ? "tool.images" : "tool.details")
            if open {
                ForEach(Array(rows.enumerated()), id: \.offset) { _, item in
                    if let input = item.input, !input.isEmpty {
                        CodePanel(text: input, language: item.title ?? "输入")
                    }
                    if let output = item.output, !output.isEmpty { CodePanel(text: output, language: "输出") }
                    if item.truncated == true { Text("电脑仅提供部分内容").font(.caption) }
                    ForEach(item.files ?? []) { file in ChatFile(ref: file, api: api, thread: thread) }
                }
            }
        }
    }
}

struct RunningStatus: View {
    let thread: Conversation
    var body: some View {
        let activity = thread.activity
        let start = activity?.startedAtMs ?? thread.turns.last?.startedAtMs
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: "book")
                Text(activity?.summary.flatMap { $0.isEmpty ? nil : $0 } ?? activity?.label ?? "正在运行")
            }
            if let start, start > 0 {
                HStack {
                    if activity?.persistent == true { Spacer(); Divider().frame(height: 10); Text("持续模式") }
                    Text(Date(timeIntervalSince1970: start / 1000), style: .timer).monospacedDigit().fixedSize()
                    if activity?.persistent == true { Divider().frame(height: 10); Spacer() }
                }.font(.caption)
            }
        }.font(.subheadline).foregroundStyle(LANStyle.muted)
    }
}
