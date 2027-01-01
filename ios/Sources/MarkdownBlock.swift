import Foundation

enum MarkdownBlock {
    case paragraph(String), title(Int, String), quote(String), code(String, String), rule
    case table([[String]])

    var prose: String? {
        switch self {
        case .paragraph(let text), .title(_, let text), .quote(let text): return text
        case .rule, .code, .table: return nil
        }
    }

    static func inline(_ source: String) -> AttributedString {
        (try? AttributedString(markdown: source, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace)))
            ?? AttributedString(source)
    }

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
