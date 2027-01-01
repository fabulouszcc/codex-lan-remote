import SwiftUI
import PhotosUI

struct ConversationView: View {
    let chat: Chat
    let api: Gateway
    let canCreate: Bool
    let created: (Chat) -> Void
    @EnvironmentObject private var store: Store
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var thread: Conversation?
    @State private var reveal: ReplyReveal?
    @State private var connected = false
    @State private var error: String?
    @State private var revision = 0
    @State private var discard = false
    @State private var modelPicker = false
    @State private var skillPicker = false
    @State private var importing = false
    @State private var photoPicker = false
    @State private var photos: [PhotosPickerItem] = []
    @State private var fileError: String?
    @State private var readingFiles = false
    @State private var interrupt: String?
    @State private var compact = false
    @State private var settings = false
    @State private var actionSheet: ChatCommand?
    @State private var newChat = false
    @StateObject private var monitor = RunMonitor()
    @AppStorage("liveActivity") private var liveActivity = false

    private var active: Bool { connected && polling && !busy }
    private var extras: Bool { store.skills[scope] != nil || store.attachments[scope]?.isEmpty == false }
    private var showError: Binding<Bool> {
        Binding(get: { fileError != nil }, set: { if !$0 { fileError = nil } })
    }

    private var scope: Scope { Scope(computer: api.fingerprint, thread: chat.id) }
    private var polling: Bool { phase == .active && store.api === api }
    private var busy: Bool { store.busy.contains(scope) || store.pending(scope) != nil }
    private var draft: String { store.drafts[scope] ?? "" }
    private var status: String {
        if let error { return error }
        guard let thread else { return "同步聊天…" }
        guard connected, thread.live else { return thread.historyReady ? "仅查看历史" : "等待桌面连接" }
        if thread.waiting { return thread.approvals?.isEmpty == false ? "等待审批" : "等待输入" }
        if !thread.writable { return "桌面已连接 · 只读" }
        return thread.activeTurnId.isEmpty ? "桌面已就绪" : "正在运行"
    }

    @Environment(\.dismiss) private var dismiss
    @FocusState private var editing: Bool
    @State private var locating = false
    @State private var visibleTurn: String?
    @State private var search = ""
    @State private var selection: TextSelection?

    var body: some View {
        VStack(spacing: 0) {
            transcript
            if let thread, thread.waiting {
                RequestCards(thread: thread, scope: scope, enabled: active)
                    .id(thread.activeTurnId).padding(.horizontal, 10).padding(.vertical, 5)
            }
            composer
        }
        .foregroundStyle(LANStyle.foreground)
        .background(LANStyle.background.ignoresSafeArea())
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .toolbarBackground(LANStyle.background, for: .navigationBar)
        #endif
        .toolbar {
            ToolbarItem(placement: .principal) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(chat.name).font(.headline).lineLimit(1)
                    HStack(spacing: 6) {
                        Circle().fill(connected && thread?.live == true ? LANStyle.live : .orange)
                            .frame(width: 6, height: 6)
                        Text(status).font(.caption).foregroundStyle(LANStyle.muted)
                            .lineLimit(1).minimumScaleFactor(0.85)
                    }
                }.foregroundStyle(LANStyle.foreground)
            }
            ToolbarItem {
                Menu {
                    Button("会话列表", systemImage: "sidebar.left") { dismiss() }
                    Button("定位对话", systemImage: "list.bullet") { locating = true }
                        .disabled(thread?.turns.isEmpty != false)
                    if let thread, thread.allows("compact"), thread.activeTurnId.isEmpty {
                        Button("压缩上下文", systemImage: "arrow.down.right.and.arrow.up.left") { compact = true }
                            .disabled(!active)
                    }
                    Button("设置", systemImage: "gearshape") { settings = true }
                    Button("重新同步", systemImage: "arrow.clockwise") { revision += 1 }
                } label: { Label("会话选项", systemImage: "ellipsis").foregroundStyle(LANStyle.foreground) }
            }
        }
        .sheet(isPresented: $settings) { Preferences() }
        .sheet(isPresented: $newChat) { CreateChat(api: api, chats: [chat], preferred: chat.id, created: created) }
        .sheet(item: $actionSheet) { action in commandSheet(action) }
        .overlayPreferenceValue(ModelAnchor.self) { anchor in
            if let anchor, let thread {
                ModelOverlay(anchor: anchor, api: api, scope: scope, thread: thread, enabled: active,
                             presented: $modelPicker)
            }
        }
        .onChange(of: connected && thread?.allows("model") == true) { _, available in
            if !available { modelPicker = false }
        }
        .sheet(isPresented: $skillPicker) { SkillPicker(api: api, scope: scope) }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data], allowsMultipleSelection: true) { result in
            if case .success(let urls) = result { collect { try await LocalFile.collect(urls) } }
            else { fileError = "无法读取所选文件。" }
        }
        .photosPicker(isPresented: $photoPicker, selection: $photos, maxSelectionCount: 8, matching: .images)
        .onChange(of: photos) { _, items in
            if !items.isEmpty { photos.removeAll(); collect { try await LocalFile.collect(items) } }
        }
        .alert("无法添加附件", isPresented: showError) { Button("确定") {} } message: { Text(fileError ?? "") }
        .confirmationDialog("停止当前任务？",
            isPresented: Binding(get: { interrupt != nil }, set: { if !$0 { interrupt = nil } }),
            titleVisibility: .visible, presenting: interrupt) { turn in
            Button("确认停止", role: .destructive) {
                if let thread, active { Task { await store.control("interrupt", thread: thread, scope: scope, turn: turn) } }
            }
        }
        .confirmationDialog("让桌面压缩聊天上下文？", isPresented: $compact, titleVisibility: .visible) {
            Button("压缩上下文") {
                if let thread, active, thread.activeTurnId.isEmpty {
                    Task { await store.control("compact", thread: thread, scope: scope) }
                }
            }
        }
        .onChange(of: phase) { _, next in
            if next != .active { reveal = nil }
            if next == .background { monitor.finishRead(api: api, chat: chat.id) }
            if next == .active { monitor.stopRead() }
        }
        .onChange(of: reduceMotion) { if reduceMotion { reveal = nil } }
        .onChange(of: liveActivity) { revision += 1 }
        .onDisappear { reveal = nil; monitor.close() }
        .task(id: polling ? revision : nil) {
            connected = false
            reveal = nil
            guard polling else { return }
            await synchronize()
        }
    }

    private func collect(_ load: @escaping () async throws -> [LocalFile]) {
        readingFiles = true
        Task {
            defer { readingFiles = false }
            do { try store.attach(try await load(), scope: scope) }
            catch { fileError = (error as? LANError)?.localizedDescription ?? "文件不可用，请重新选择。" }
        }
    }

    private var transcript: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 16) {
                    ForEach(thread?.turns ?? []) { turn in
                        TurnView(turn: turn, api: api, thread: chat.id,
                                 reveal: polling && !reduceMotion && reveal?.turnID == turn.id ? reveal : nil)
                            .equatable().id(turn.id)
                    }
                    if connected, let thread, thread.live, !thread.activeTurnId.isEmpty, !thread.waiting {
                        RunningStatus(thread: thread)
                    }
                    if let thread {
                        ForEach(thread.queuedMessages ?? []) { row in
                            HStack {
                                Label(row.text.isEmpty ? "排队附件" : row.text, systemImage: "clock")
                                    .lineLimit(3).font(.footnote)
                                Spacer()
                                if row.removable == true && thread.allows("queue") {
                                    Button("移除", systemImage: "xmark") {
                                        Task { await store.control("queue-remove", thread: thread, scope: scope,
                                                                   fields: ["messageId": row.id]) }
                                    }.disabled(!active).accessibilityIdentifier("queue.remove")
                                }
                            }.padding(12).background(LANStyle.card, in: RoundedRectangle(cornerRadius: 12))
                        }
                    }
                }.scrollTargetLayout().padding(16)
            }
            .onScrollTargetVisibilityChange(idType: String.self, threshold: 0.1) { ids in
                if let first = ids.first { visibleTurn = first }
            }
            .overlay(alignment: .trailing) {
                if let turns = thread?.turns, turns.count >= 3 {
                    ConversationRail(turns: turns, active: visibleTurn, jump: { id in
                        proxy.scrollTo(id, anchor: .top)
                    }, list: { locating = true })
                }
            }
            .defaultScrollAnchor(.bottom)
            .defaultScrollAnchor(.top, for: .alignment)
            .scrollDismissesKeyboard(.interactively)
            .onChange(of: thread?.turns.last?.id) { _, id in
                if let id { proxy.scrollTo(id, anchor: .bottom) }
            }
            .sheet(isPresented: $locating) {
                NavigationStack {
                    List((thread?.turns ?? []).filter { turn in
                        search.isEmpty || turn.rows.contains { $0.displayText.localizedCaseInsensitiveContains(search) }
                    }) { turn in
                        Button {
                            locating = false
                            proxy.scrollTo(turn.id, anchor: .top)
                        } label: {
                            Text(turn.rows.first(where: { $0.type == "user" })?.displayText ?? turn.input ?? "查看回复")
                                .lineLimit(2).foregroundStyle(LANStyle.foreground)
                        }
                    }
                    .searchable(text: $search, prompt: "搜索问题或回复")
                    .navigationTitle("快捷定位")
                    .toolbar { Button("取消") { locating = false } }
                }
            }
        }
    }

    private var commands: [ChatCommand] {
        ChatCommand.allCases.filter { $0.available(thread, canCreate: canCreate, active: active) }
    }

    private func run(_ action: ChatCommand) {
        guard commands.contains(action) else { return }
        editing = false
        store.drafts[scope] = nil
        switch action {
        case .settings, .usage: settings = true
        case .new: newChat = true
        case .compact: compact = true
        case .model: modelPicker = true
        case .skills: skillPicker = true
        case .search: locating = true
        case .sync: revision += 1
        default: actionSheet = action
        }
    }

    @ViewBuilder private func commandSheet(_ action: ChatCommand) -> some View {
        NavigationStack {
            List {
                if action == .status {
                    LabeledContent("电脑", value: store.computer?.name ?? "")
                    LabeledContent("聊天", value: chat.name)
                    LabeledContent("状态", value: status)
                    LabeledContent("模型") { ModelLabel(thread: thread, choice: nil) }
                    LabeledContent("排队消息", value: String(thread?.queuedMessages?.count ?? 0))
                } else if action == .queue {
                    if thread?.queuedMessages?.isEmpty != false { Text("没有排队消息") }
                    ForEach(thread?.queuedMessages ?? []) { row in
                        Text(row.text.isEmpty ? "排队附件" : row.text)
                    }
                } else {
                    ForEach(commands) { command in LabeledContent(command.text, value: command.title) }
                }
            }
            .navigationTitle(action.title).navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("完成") { actionSheet = nil } }
        }
    }

    private var composer: some View {
        VStack(spacing: 4) {
            if draft.hasPrefix("/"), draft.count < 32, editing, !extras {
                let matches = commands.filter { $0.text.hasPrefix(draft.lowercased()) }
                if !matches.isEmpty { ChatCommands(items: matches, select: run) }
            }
            if let operation = store.pending(scope), !store.busy.contains(scope) {
                HStack {
                    Button("核对回执") { Task { await store.reconcile(scope) } }
                    Button("已自行核对") { discard = true }
                }.confirmationDialog("请先在聊天里确认结果，清除回执不会撤销已提交的消息。",
                    isPresented: $discard, titleVisibility: .visible) {
                    Button("清除本地回执", role: .destructive) { store.settle(operation, accepted: nil) }
                }
            }
            VStack(spacing: 0) {
                if extras { DraftBar(scope: scope, busy: busy) }
                if readingFiles { ProgressView("读取附件…") }
                editor
                HStack(spacing: 10) {
                    insertMenu
                    Spacer(minLength: 0)
                    if let thread, thread.allows("queue"), !thread.activeTurnId.isEmpty, !thread.waiting {
                        Button("排队", systemImage: "text.append") {
                            editing = false
                            Task { await store.send(thread, scope: scope, queued: true) }
                        }.labelStyle(.iconOnly).font(.subheadline)
                            .accessibilityIdentifier("composer.queue")
                            .disabled(!active || readingFiles || !store.canSend(thread, scope: scope, queued: true))
                    }
                    if let thread, thread.allows("model") {
                        Button { modelPicker = true } label: {
                            HStack(spacing: 3) {
                                ModelLabel(thread: thread, choice: thread.nextTurn ? store.models[scope] : nil)
                                Image(systemName: "chevron.down").font(.system(size: 12)).foregroundStyle(LANStyle.muted)
                            }.foregroundStyle(LANStyle.foreground).frame(minHeight: 44)
                        }
                        .disabled(!active).accessibilityIdentifier("composer.model")
                        .anchorPreference(key: ModelAnchor.self, value: .bounds) { $0 }
                    } else { ModelLabel(thread: thread, choice: nil) }
                    sendButton
                }.frame(minHeight: 44)
            }
            .padding(.top, 4).padding(.bottom, 5).padding(.leading, 5).padding(.trailing, 8)
            .background(LANStyle.composer, in: RoundedRectangle(cornerRadius: 19))
            .overlay(RoundedRectangle(cornerRadius: 19).strokeBorder(LANStyle.border))
            if let note = error ?? store.notices[scope] {
                Text(note).font(.caption2).foregroundStyle(LANStyle.muted)
                    .multilineTextAlignment(.center)
            }
        }.padding(.horizontal, 10).padding(.bottom, 9)
    }

    private var editor: some View {
        let hint = connected && !editing && !extras
            ? thread?.suggestion(draft: draft, busy: busy, sentTurn: store.sentTurn[scope]) : nil
        return HStack(alignment: .top, spacing: 0) {
            ZStack(alignment: .topLeading) {
                TextField("和 Codex 一起工作", text: Binding(get: { draft }, set: { store.drafts[scope] = $0 }),
                          selection: $selection, axis: .vertical)
                    .accessibilityIdentifier("composer.text")
                    .focused($editing).lineLimit(1...6).textFieldStyle(.plain)
                    .onChange(of: draft.isEmpty) { if draft.isEmpty { selection = nil } }
                    .opacity(hint == nil ? 1 : 0).accessibilityHidden(hint != nil)
                if let hint {
                    HintViewport(text: hint)
                        .id([thread?.promptSuggestion?.turnId ?? "", hint])
                        .contentShape(Rectangle())
                        .onTapGesture { editing = true }
                        .accessibilityHint("轻点输入，上下滑动查看全文")
                }
            }
            .font(.callout).lineSpacing(4).padding(.horizontal, 10)
            .padding(.top, 10).padding(.bottom, 12).frame(maxWidth: .infinity, minHeight: 46)
            if let hint {
                Button("填入") {
                    if draft.isEmpty && hint == thread?.suggestion(draft: draft, busy: busy, sentTurn: store.sentTurn[scope]) {
                        store.drafts[scope] = hint
                    }
                }.font(.subheadline).foregroundStyle(LANStyle.accent)
                    .frame(minWidth: 48, minHeight: 46).fixedSize()
            }
        }
    }

    private var insertMenu: some View {
        Menu {
            if let thread, thread.allows("attachments") {
                Button("照片", systemImage: "photo.on.rectangle") { photoPicker = true }.disabled(!active || readingFiles)
                Button("文件", systemImage: "folder") { importing = true }.disabled(!active || readingFiles)
            }
            if let thread, thread.allows("skills") {
                Button("技能", systemImage: "sparkles") { skillPicker = true }.disabled(!active)
            }
            Button("插入代码块", systemImage: "chevron.left.forwardslash.chevron.right") {
                let fence = String(repeating: "`", count: 3)
                insert { selected in fence + "\n" + selected + "\n" + fence + "\n" }
            }
            if let reply = thread?.turns.last?.rows.last(where: { $0.type == "message" })?.text {
                Button("引用上一条回复", systemImage: "arrowshape.turn.up.left") {
                    insert { _ in "> " + reply.replacingOccurrences(of: "\n", with: "\n> ") + "\n\n" }
                }
            }
        } label: {
            Image(systemName: "plus").font(.title3)
                .foregroundStyle(LANStyle.foreground).frame(width: 44, height: 44)
        }.accessibilityLabel("添加内容")
    }

    private func insert(_ make: (String) -> String) {
        var value = draft
        var range = value.endIndex..<value.endIndex
        if case .selection(let selected) = selection?.indices,
           let start = selected.lowerBound.samePosition(in: value),
           let end = selected.upperBound.samePosition(in: value) {
            range = start..<end
        }
        let prefix = range.lowerBound == value.startIndex || value[..<range.lowerBound].hasSuffix("\n") ? "" : "\n"
        let block = prefix + make(String(value[range]))
        let index = value.distance(from: value.startIndex, to: range.lowerBound) + block.count
        value.replaceSubrange(range, with: block)
        store.drafts[scope] = value
        selection = TextSelection(insertionPoint: value.index(value.startIndex, offsetBy: min(index, value.count)))
        editing = true
    }

    @ViewBuilder private var sendButton: some View {
        let enabled = active && !readingFiles && thread.map { store.canSend($0, scope: scope) } == true
        if !extras, let command = commands.first(where: { $0.text == draft.lowercased() }) {
            Button { run(command) } label: { roundIcon("return", true) }
                .accessibilityLabel(command.title)
        } else if let thread, !thread.activeTurnId.isEmpty, thread.allows("interrupt"), !enabled {
            Button { interrupt = thread.activeTurnId } label: {
                roundIcon("stop.fill", active)
            }.disabled(!active).accessibilityLabel("停止任务").accessibilityIdentifier("composer.stop")
        } else {
            Button {
                if let thread, enabled {
                    editing = false
                    Task { await store.send(thread, scope: scope) }
                }
            } label: { roundIcon("arrow.up", enabled) }
            .buttonStyle(.plain).accessibilityLabel(thread?.operation == "steer" ? "插话" : "发送")
            .accessibilityIdentifier("composer.send").disabled(!enabled)
        }
    }

    private func roundIcon(_ symbol: String, _ enabled: Bool) -> some View {
        Image(systemName: symbol).font(.body.weight(.medium)).foregroundStyle(LANStyle.background)
            .frame(width: 38, height: 38).background(LANStyle.foreground, in: Circle())
            .opacity(enabled ? 1 : 0.35).frame(width: 44, height: 44).contentShape(Rectangle())
    }

    private func synchronize() async {
        var retryMilliseconds = 500
        while !Task.isCancelled && polling {
            do {
                try await api.select(chat.id)
                var current = try await api.foregroundUpdate(chat.id)
                guard !Task.isCancelled && polling else { return }
                async let receipt: Void = store.reconcile(scope)
                var previous: ChatUpdate?
                while !Task.isCancelled && polling {
                    retryMilliseconds = 500
                    // Keep the next poll open independently of both rendering and ActivityKit.
                    let baseline = current
                    async let next = api.foregroundUpdate(chat.id, after: baseline)
                    let plan = ReplyReveal.next(from: previous, to: current, carrying: reveal,
                                                reduceMotion: reduceMotion, now: ProcessInfo.processInfo.systemUptime)
                    if reveal !== plan { reveal = plan }
                    previous = current
                    if thread != current.thread { thread = current.thread }
                    if connected != current.connected { connected = current.connected }
                    if error != nil { error = nil }
                    monitor.observedVersion = current.version
                    await monitor.observe(current.thread, connected: current.connected)
                    current = try await next
                }
                _ = await receipt
            } catch {
                guard !Task.isCancelled && polling else { return }
                connected = false
                reveal = nil
                self.error = LANError.message(error)
                if case LANError.request(let status) = error, [401, 403, 404].contains(status) { return }
                let transient = (error as? URLError).map {
                    [.networkConnectionLost, .timedOut, .cannotConnectToHost].contains($0.code)
                } ?? false
                try? await Task.sleep(for: .milliseconds(transient ? retryMilliseconds : 5_000))
                retryMilliseconds = min(5_000, retryMilliseconds * 2)
            }
        }
    }
}

private struct HintViewport: View {
    let text: String
    @ScaledMetric private var limit: CGFloat = 92
    @State private var contentHeight: CGFloat = 44

    var body: some View {
        ScrollView(.vertical) {
            Text(text)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .foregroundStyle(LANStyle.muted)
                .onGeometryChange(for: CGFloat.self) { ceil($0.size.height) } action: {
                    contentHeight = $0
                }
        }
        .accessibilityIdentifier("composer.recommendation")
        .scrollIndicators(.hidden)
        .scrollBounceBehavior(.basedOnSize)
        .frame(height: min(limit, max(1, contentHeight)))
    }
}
