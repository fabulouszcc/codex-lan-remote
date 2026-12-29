import SwiftUI

// Android shows this rail when a chat contains at least three turns.
// Dragging only previews a position. Release to navigate, slide left to cancel.
struct ConversationRail: View {
    let turns: [Turn]
    let active: String?
    let jump: (String) -> Void
    let list: () -> Void
    @State private var hover: Int?
    @State private var y: CGFloat = 0
    @State private var start = 0
    @State private var edge = 0

    private var window: Int { min(turns.count, 15) }
    private var focus: Int { turns.firstIndex { $0.id == active } ?? max(0, turns.count - 1) }
    private var first: Int { hover == nil ? viewport(focus - window / 2) : viewport(start) }

    var body: some View {
        GeometryReader { bounds in
            let height = min(bounds.size.height, CGFloat(window) * 16 + 16)
            let row = (height - 16) / CGFloat(max(1, window))
            VStack(alignment: .trailing, spacing: 0) {
                ForEach(first..<(first + window), id: \.self) { index in
                    let selected = index == (hover ?? focus)
                    Capsule().fill(selected ? LANStyle.accent : LANStyle.muted.opacity(0.4))
                        .frame(width: selected ? 14 : 8, height: selected ? 3 : 2)
                        .frame(height: max(1, row))
                }
            }
            .padding(.trailing, 4)
            .frame(width: 36, height: max(0, height), alignment: .trailing)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 2)
                    .onChanged { event in
                        if event.translation.width < -48 { clear(); return }
                        if hover == nil { start = first }
                        y = event.location.y
                        hover = position(rowHeight: row)
                        edge = y < 10 ? -1 : y > height - 10 ? 1 : 0
                    }
                    .onEnded { _ in
                        if let hover, turns.indices.contains(hover) { jump(turns[hover].id) }
                        clear()
                    }
            )
            .onTapGesture { list() }
            .task(id: edge) {
                while edge != 0, !Task.isCancelled {
                    do { try await Task.sleep(for: .milliseconds(120)) } catch { return }
                    start = viewport(start + edge)
                    hover = position(rowHeight: row)
                }
            }
            .onChange(of: turns.map(\.id)) { clear() }
            .overlay(alignment: .trailing) {
                if let hover, turns.indices.contains(hover) {
                    let turn = turns[hover]
                    VStack(alignment: .leading, spacing: 6) {
                        Text("\(hover + 1) / \(turns.count)").font(.caption)
                        Text(turn.rows.first(where: { $0.type == "user" })?.displayText ?? turn.input ?? "查看回复")
                            .font(.subheadline.weight(.medium)).lineLimit(2)
                        if let answer = turn.rows.last(where: { $0.type == "message" })?.displayText {
                            Text(answer).lineLimit(2).font(.caption).foregroundStyle(LANStyle.muted)
                        }
                    }
                    .frame(width: 200, alignment: .leading).padding(12)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))
                    .offset(x: -34, y: min(max(0, height - 54), max(54, y)) - height / 2)
                    .allowsHitTesting(false)
                }
            }
            .frame(maxHeight: .infinity)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("定位对话").accessibilityAddTraits(.isButton)
            .accessibilityAction { list() }
        }.frame(width: 36)
    }

    private func viewport(_ index: Int) -> Int { min(max(0, turns.count - window), max(0, index)) }
    private func position(rowHeight: CGFloat) -> Int {
        start + min(max(0, window - 1), max(0, Int((y - 8) / max(1, rowHeight))))
    }
    private func clear() { hover = nil; edge = 0 }
}
