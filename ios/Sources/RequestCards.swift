import SwiftUI

struct RequestCards: View {
    let thread: Conversation
    let scope: Scope
    let enabled: Bool
    @EnvironmentObject private var store: Store
    @State private var collapsed = false
    @State private var height: CGFloat = 180

    var body: some View {
        VStack(spacing: 4) {
            HStack {
                Image(systemName: "bubble.left.and.exclamationmark.bubble.right")
                Text(thread.approvals?.isEmpty == false ? "等待审批" : "等待输入")
                    .fontWeight(.medium)
                Spacer()
                Button(collapsed ? "继续处理" : "暂不回复") { collapsed.toggle() }
                    .accessibilityIdentifier("request.collapse")
            }.font(.subheadline).frame(minHeight: 36)
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    ForEach(thread.questions ?? []) { request in
                        AnswerCard(request: request, thread: thread, scope: scope, enabled: enabled,
                                   collapsed: collapsed, draft: QuestionDraft(request))
                            .id(request.questions)
                    }
                    ForEach(thread.approvals ?? []) { request in
                        ApprovalCard(request: request, thread: thread, scope: scope, enabled: enabled)
                    }
                    ForEach(Array((thread.attentionRequests ?? []).enumerated()), id: \.offset) { _, item in
                        Text(item.title ?? "请在电脑上处理").font(.headline)
                        Text(item.message ?? "").foregroundStyle(LANStyle.muted)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .onGeometryChange(for: CGFloat.self) { ceil($0.size.height) } action: { height = $0 }
            }
            .scrollDismissesKeyboard(.interactively)
            .scrollBounceBehavior(.basedOnSize)
            .frame(height: collapsed ? 0 : min(300, height))
            .clipped().accessibilityHidden(collapsed)
        }
        .padding(.horizontal, 14).padding(.vertical, 8)
        .background(LANStyle.card, in: RoundedRectangle(cornerRadius: 18))
    }
}

private struct AnswerCard: View {
    let request: QuestionRequest
    let thread: Conversation
    let scope: Scope
    let enabled: Bool
    let collapsed: Bool
    @EnvironmentObject private var store: Store
    @Environment(\.scenePhase) private var phase
    @State var draft: QuestionDraft
    @State private var sent = false
    @FocusState private var focus: String?
    private var canReply: Bool {
        request.readOnly != true && request.turnId == thread.activeTurnId && thread.allows("answer")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(request.questions) { field in
                if let header = field.header { Text(header).font(.caption).foregroundStyle(LANStyle.muted) }
                Text(field.title).font(.subheadline.weight(.medium)).fixedSize(horizontal: false, vertical: true)
                ForEach(Array((field.options ?? []).enumerated()), id: \.offset) { index, option in
                    let selected = draft.choices[field.id] == index
                    Button {
                        draft.choose(index, for: field)
                        focus = nil
                    } label: {
                        HStack(alignment: .center, spacing: 10) {
                            Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(selected ? LANStyle.accent : LANStyle.muted)
                            VStack(alignment: .leading) {
                                Text(option.label)
                                    .fontWeight(selected ? .semibold : .regular)
                                    .foregroundStyle(selected ? LANStyle.accent : LANStyle.foreground)
                                if let detail = option.description, !detail.isEmpty {
                                    Text(detail).font(.footnote).foregroundStyle(LANStyle.muted)
                                }
                            }.multilineTextAlignment(.leading)
                        }
                        .padding(.horizontal, 10).padding(.vertical, 4)
                        .frame(maxWidth: .infinity, minHeight: 42, alignment: .leading)
                        .background(selected ? LANStyle.accent.opacity(0.12) : .clear, in: RoundedRectangle(cornerRadius: 12))
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                    .accessibilityIdentifier("answer.option.\(index)")
                }
                if field.canType {
                    let value = Binding<String>(get: { draft.choices[field.id] == nil ? draft.values[field.id] ?? "" : "" },
                        set: { draft.edit($0, for: field) })
                    let placeholder = field.placeholder ?? (field.options?.isEmpty == false ? "其他回答" : "输入回答")
                    Group {
                        if field.isSecret == true { SecureField(placeholder, text: value) }
                        else { TextField(placeholder, text: value, axis: .vertical).lineLimit(1...5) }
                    }
                    .focused($focus, equals: field.id)
                    .autocorrectionDisabled().textInputAutocapitalization(.never)
                    .padding(10).background(LANStyle.field, in: RoundedRectangle(cornerRadius: 10))
                }
            }
            if !canReply {
                Label("请在电脑端完成此请求", systemImage: "desktopcomputer")
            } else if request.submitting == true || sent {
                Text("已提交，等待桌面确认")
            } else {
                Button("提交回答") {
                    guard let fields = request.reply(draft.values) else { return }
                    focus = nil
                    Task {
                        sent = await store.control("answer", thread: thread, scope: scope,
                                                   turn: request.turnId, fields: fields)
                        if sent { draft.clearSecrets(request) }
                    }
                }.buttonStyle(LANAction()).disabled(request.reply(draft.values) == nil)
                    .accessibilityIdentifier("answer.submit")
            }
        }
        .font(.subheadline)
        .disabled(!canReply || !enabled || request.submitting == true || sent)
        .onChange(of: collapsed || phase != .active) { _, hidden in
            if hidden {
                focus = nil
                draft.clearSecrets(request)
            }
        }
    }
}

private struct ApprovalCard: View {
    let request: Approval
    let thread: Conversation
    let scope: Scope
    let enabled: Bool
    @EnvironmentObject private var store: Store
    @State private var confirm = false
    @State private var sent = false
    private let decisions = ["accept": "允许一次", "decline": "拒绝", "cancel": "取消任务"]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(request.kind == "file" ? "允许修改文件？" : "允许运行命令？").font(.headline)
            if let reason = request.reason { Text(reason) }
            if let directory = request.cwd { Text(directory).font(.footnote).foregroundStyle(LANStyle.muted) }
            if let command = request.command { CodePanel(text: command, language: "命令") }
            ForEach(Array((request.changes ?? []).enumerated()), id: \.offset) { _, change in
                if let path = change.path { Text(path).textSelection(.enabled) }
                if let diff = change.diff { CodePanel(text: diff, language: "diff") }
            }
            if sent || request.submitting == true { Text("已提交，等待桌面确认") }
            else if thread.allows("approvals") && request.turnId == thread.activeTurnId &&
                        request.decisions.contains(where: { decisions[$0] != nil }) {
                HStack(spacing: 6) {
                    ForEach(request.decisions, id: \.self) { decision in
                        if let label = decisions[decision] {
                            Button(label) {
                                if decision == "accept" { confirm = true } else { decide(decision) }
                            }.buttonStyle(LANAction(primary: decision == "accept"))
                                .accessibilityIdentifier("approval." + decision)
                        }
                    }
                }.disabled(!enabled)
                .confirmationDialog("已核对以上操作，允许电脑执行一次？", isPresented: $confirm, titleVisibility: .visible) {
                    Button("允许一次") { decide("accept") }
                    Button("返回", role: .cancel) {}
                }
            } else { Text("请在电脑端处理此审批。") }
        }.font(.subheadline)
    }

    private func decide(_ decision: String) {
        guard enabled, !sent, request.decisions.contains(decision), request.submitting != true else { return }
        Task {
            sent = await store.control("approve", thread: thread, scope: scope, turn: request.turnId,
                fields: ["requestId": request.id.raw, "decision": decision])
        }
    }
}
