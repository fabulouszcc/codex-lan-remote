import SwiftUI

// Only the presentation is paced. The synchronized conversation, completion
// status and controls always use the full, latest snapshot.
final class ReplyReveal {
    private struct Batch {
        let end: Int
        let time: TimeInterval
    }

    // Use a single character clock across paragraphs. Code, tables and dividers
    // are atomic and consume no ticks. Reuse parsed Markdown on every frame.
    private struct Body {
        struct Part {
            let styled: AttributedString?
            let range: Range<Int>
        }

        let blocks: [MarkdownBlock]
        let parts: [Part]
        var count: Int { parts.last?.range.upperBound ?? 0 }

        init(_ text: String) {
            blocks = MarkdownBlock.parse(text.trimmingCharacters(in: .newlines))
            var offset = 0
            parts = blocks.map { block in
                let styled = block.prose.map(MarkdownBlock.inline)
                let start = offset
                offset += styled?.characters.count ?? 0
                return Part(styled: styled, range: start..<offset)
            }
        }

        func extends(_ earlier: Body) -> Bool {
            guard earlier.parts.count <= parts.count else { return false }
            for (old, new) in zip(earlier.parts, parts) {
                guard old.range.lowerBound == new.range.lowerBound else { return false }
                if let text = old.styled, new.styled?.characters.starts(with: text.characters) != true {
                    return false
                }
            }
            return true
        }
    }

    let turnID: String
    let started: TimeInterval
    private let body: Body
    var blocks: [MarkdownBlock] { body.blocks }
    var count: Int { body.count }
    private let batches: [Batch]
    private let initial: Int
    private let fade: TimeInterval
    static let tick = 0.033

    static func next(from previous: ChatUpdate?, to current: ChatUpdate, carrying plan: ReplyReveal?,
                     reduceMotion: Bool, now: TimeInterval) -> ReplyReveal? {
        guard !reduceMotion, let previous, previous.scope == current.scope, current.incremental,
              previous.connected, current.connected, previous.thread.live, current.thread.live,
              previous.thread.historyReady, current.thread.historyReady, !current.thread.waiting,
              let turn = current.thread.turns.last, !turn.id.isEmpty, turn.failureReason?.isEmpty != false,
              turn.status == "inProgress" || turn.status == "completed",
              current.thread.activeTurnId == turn.id ||
                  (turn.status == "completed" && current.thread.activeTurnId.isEmpty) else { return nil }

        let old = previous.thread.turns.last
        let sameTurn = old?.id == turn.id
        // A running ID can precede its first (possibly empty) timeline.
        let observed = previous.thread.activeTurnId == turn.id &&
            (sameTurn ? old?.status == "inProgress" : !previous.thread.turns.contains { $0.id == turn.id })
        let continuing = plan?.turnID == turn.id && sameTurn
        guard observed || (continuing && old?.status == "completed" && turn.status == "completed") else { return nil }

        let rows = turn.rows, before = sameTurn ? old?.rows ?? [] : []
        guard rows.count >= before.count, let row = rows.last, row.canReveal,
              let text = row.text, !text.isEmpty else { return nil }
        var prior: ReplyReveal?
        var priorText = ""
        if rows.count == before.count {
            guard let earlier = before.last, earlier.canReveal,
                  earlier.id == row.id || earlier.text?.isEmpty != false,
                  (earlier.phase == "commentary") == (row.phase == "commentary") else { return nil }
            priorText = earlier.text ?? ""
            if priorText == text { return continuing ? plan : nil }
            guard text.hasPrefix(priorText) else { return nil }
            prior = continuing ? plan : nil
        } else if let id = row.id, before.contains(where: { $0.id == id }) {
            return nil // Timeline backfill, not a new reply.
        }
        // Terminal repeats may carry the current plan, never start playback.
        guard observed else { return nil }
        return ReplyReveal(turnID: turn.id, text: text, priorText: priorText, prior: prior,
                           commentary: row.phase == "commentary", now: now)
    }

    private init?(turnID: String, text: String, priorText: String, prior: ReplyReveal?,
                  commentary: Bool, now: TimeInterval) {
        let body = Body(text)
        let old = prior?.body ?? Body(priorText)
        guard body.count > 0, body.extends(old),
              body.count > old.count || prior?.finished(at: now) == false else { return nil }
        self.turnID = turnID
        self.body = body
        started = now
        let fade = commentary ? 0.15 : 0.22
        self.fade = fade

        // Preserve visible characters and the age of their fades when an
        // append or the final snapshot arrives midway through a batch.
        let visible = prior?.visible(at: now) ?? old.count
        let initial = prior?.visible(at: now - fade) ?? visible
        self.initial = initial
        var schedule = prior?.batches.filter { $0.time <= now && $0.end > initial } ?? []
        let pending = body.count - visible
        if pending > 0 {
            if commentary {
                schedule.append(Batch(end: body.count, time: now))
            } else {
                let last = prior?.batches.last(where: { $0.time <= now })?.time
                let next = max(now, last.map { $0 + Self.tick } ?? now)
                // Spread larger bursts evenly over just under six seconds,
                // including the last fade. Never dump a remainder at the end.
                let steps = min(pending, 175)
                for index in 0..<steps {
                    let end = visible + 1 + index * (pending - 1) / max(1, steps - 1)
                    schedule.append(Batch(end: end, time: next + Double(index) * Self.tick))
                }
            }
        }
        batches = schedule
    }

    func visible(at now: TimeInterval) -> Int {
        batches.last(where: { $0.time <= now })?.end ?? initial
    }

    func finished(at now: TimeInterval) -> Bool {
        now >= (batches.last?.time ?? started) + fade
    }

    func visibleBlocks(at now: TimeInterval) -> Int {
        let shown = visible(at: now)
        return body.parts.firstIndex {
            $0.range.lowerBound > shown || ($0.range.lowerBound == shown && !$0.range.isEmpty)
        } ?? blocks.count
    }

    func rendered(block: Int = 0, at now: TimeInterval, color: Color = .primary) -> AttributedString {
        let part = body.parts[block]
        guard let styled = part.styled else { return AttributedString() }
        if finished(at: now) || part.range.upperBound <= visible(at: now - fade) { return styled }
        let shown = min(part.range.upperBound, visible(at: now))
        guard shown > part.range.lowerBound else { return AttributedString() }
        let end = styled.characters.index(styled.startIndex, offsetBy: shown - part.range.lowerBound)
        var text = AttributedString(styled[..<end])
        for index in batches.indices.reversed() {
            let batch = batches[index]
            if batch.time > now { continue }
            if batch.end <= part.range.lowerBound || now - batch.time >= fade { break }
            let start = max(part.range.lowerBound, index == 0 ? initial : batches[index - 1].end)
            guard start < shown else { continue }
            let lower = text.characters.index(text.endIndex, offsetBy: start - shown)
            let upper = text.characters.index(lower, offsetBy: min(batch.end, shown) - start)
            let x = (now - batch.time) / fade
            text[lower..<upper].foregroundColor = color.opacity(x * (1.45 - 0.45 * x))
        }
        return text
    }
}

private extension TranscriptItem {
    var canReveal: Bool {
        // completedAtMs often accompanies the very first batch of prose.
        type == "message" && delivery != "async" && files?.isEmpty != false
    }
}
