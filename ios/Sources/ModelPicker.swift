import SwiftUI

struct ModelLabel: View {
    let thread: Conversation?
    let choice: ModelChoice?
    private var name: String {
        guard let id = choice?.model ?? thread?.model, !id.isEmpty else {
            return thread?.allows("model") == true ? "选择模型" : "Codex"
        }
        return ModelChoice.name(id)
    }
    private var spokenLabel: String {
        let effort = choice?.effort ?? thread?.reasoningEffort ?? ""
        return (thread?.serviceTier == "priority" ? "⚡ " : "") + name +
            (effort.isEmpty ? "" : " " + ModelChoice.level(effort))
    }

    var body: some View {
        HStack(spacing: 4) {
            if thread?.serviceTier == "priority" { Text("⚡") }
            Text(name)
            if let effort = choice?.effort ?? thread?.reasoningEffort, !effort.isEmpty {
                Text(ModelChoice.level(effort))
                    .foregroundStyle(["ultra", "persistent"].contains(effort) ? LANStyle.effort : LANStyle.muted)
            }
        }.font(.system(size: 13)).lineLimit(1).minimumScaleFactor(0.8)
            .accessibilityElement(children: .ignore).accessibilityLabel(spokenLabel)
    }
}

struct ModelAnchor: PreferenceKey {
    static var defaultValue: Anchor<CGRect>? { nil }
    static func reduce(value: inout Anchor<CGRect>?, nextValue: () -> Anchor<CGRect>?) {
        value = nextValue() ?? value
    }
}

// Resolve the anchor on every layout so the keyboard, changing recommendation
// height and the secondary list move the popup without covering the model button.
struct ModelOverlay: View {
    let anchor: Anchor<CGRect>
    let api: Gateway
    let scope: Scope
    let thread: Conversation
    let enabled: Bool
    @Binding var presented: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        GeometryReader { bounds in
            let button = bounds[anchor]
            let width = max(1, min(thread.nextTurn ? 256 : 320, bounds.size.width - 24))
            let margin: CGFloat = thread.nextTurn ? 9 : 12
            let above = button.minY - (thread.nextTurn ? 6 : 8)
            let maxHeight = max(1, above - margin)
            let preferred = thread.nextTurn ? button.maxX - width : button.minX
            let left = max(margin, min(preferred, bounds.size.width - width - margin))
            ZStack(alignment: .topLeading) {
                if presented {
                    Button { presented = false } label: {
                        Color.clear.contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("关闭模型菜单")
                    .accessibilityIdentifier("model.dismiss")
                    ModelPicker(api: api, scope: scope, thread: thread, enabled: enabled,
                                maxHeight: maxHeight, close: { presented = false })
                        .frame(width: width, height: maxHeight, alignment: .bottom)
                        .offset(x: left, y: margin)
                        .transition(.scale(scale: 0.82, anchor: UnitPoint(x: 0.9, y: 1)).combined(with: .opacity))
                }
            }
            .frame(width: bounds.size.width, height: bounds.size.height, alignment: .topLeading)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.2), value: presented)
            .accessibilityAction(.escape) { presented = false }
        }
        .allowsHitTesting(presented)
    }
}

private struct ModelPicker: View {
    typealias Option = ModelCatalog.Option
    let api: Gateway
    let scope: Scope
    let thread: Conversation
    let enabled: Bool
    let maxHeight: CGFloat
    let close: () -> Void
    @EnvironmentObject private var store: Store
    @State private var catalog: ModelCatalog?
    @State private var listing = false
    @State private var model = ""
    @State private var effort = ""
    @State private var fast = false
    @State private var lastRegular: String?
    @State private var error: String?
    @State private var tip: String?
    @State private var saving = false
    @State private var revision = 0
    @GestureState private var preview: Int?

    private var next: Bool { thread.nextTurn }
    private var selected: Option? { catalog?.models.first { $0.id == model } }
    private var canEdit: Bool { enabled && !saving && thread.allows("model") && store.api === api }
    private var desktopModel: String { thread.model ?? catalog?.current?.model ?? "" }
    private var desktopEffort: String { thread.reasoningEffort ?? catalog?.current?.effort ?? "" }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: next ? 18 : 22, style: .circular)
        Group {
            if let error {
                VStack(spacing: 8) {
                    Text(error).font(.footnote)
                    Button("重新读取") { revision += 1 }
                }.padding(12)
            } else if let catalog {
                if let selected, !listing {
                    compact(selected)
                } else {
                    modelList(catalog.models)
                }
            } else {
                ProgressView("读取电脑模型…").font(.footnote).padding(12)
            }
        }
        .frame(maxWidth: .infinity)
        .foregroundStyle(LANStyle.foreground)
        .background(next ? LANStyle.modelMenu : LANStyle.legacyMenu, in: shape)
        .overlay(shape.strokeBorder(LANStyle.menuBorder, lineWidth: next ? 0.5 : 1))
        .shadow(color: .black.opacity(0.24), radius: 12, y: 4)
        .contentShape(shape)
        .buttonStyle(.plain)
        .overlay(alignment: .top) {
            if let tip {
                Text(tip).font(.caption).multilineTextAlignment(.center)
                    .padding(.horizontal, 12).padding(.vertical, 8)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))
                    .fixedSize(horizontal: false, vertical: true)
                    .offset(y: -60)
                    .allowsHitTesting(false)
            }
        }
        .task(id: tip) {
            guard tip != nil else { return }
            do { try await Task.sleep(for: .seconds(2.5)); tip = nil } catch {}
        }
        .task(id: revision) { await load() }
    }

    private func load() async {
        error = nil
        do {
            let response = try await api.models(scope.thread)
            try Task.checkCancellation()
            guard store.api === api else { close(); return }
            guard !response.models.isEmpty else { error = "电脑未提供可选模型"; return }
            guard next || response.modelSelectionMode != "nextTurn" else {
                error = "模型设置已变化，请重新同步聊天。"; return
            }
            catalog = response
            if next {
                let draft = store.models[scope]
                model = draft?.model ?? desktopModel
                effort = draft?.effort ?? desktopEffort
                fast = thread.serviceTier == "priority"
            } else if let item = response.models.first(where: { $0.id == response.current?.model }) ?? response.models.first {
                model = item.id
                effort = item.initial(preferred: response.current?.effort) ?? ""
                fast = response.current?.serviceTier == "priority"
            }
            listing = selected == nil
        } catch {
            if !Task.isCancelled { self.error = LANError.message(error) }
        }
    }

    private func compact(_ item: Option) -> some View {
        let levels = item.sliderLevels(current: effort, nextTurn: next)
        let index = levels.firstIndex(of: effort == "persistent" && next ? lastRegular ?? "" : effort)
            ?? (effort == "persistent" ? max(0, levels.count - 1) : 0)
        let showing = preview.flatMap { levels.indices.contains($0) ? levels[$0] : nil } ?? effort
        let extra = showing == "ultra" || (next && showing == "persistent")
        let title = showing.isEmpty ? "选择强度" : ModelChoice.level(showing)
        return VStack(spacing: 0) {
            HStack(alignment: .top, spacing: 0) {
                speedButton(item, extra: extra)
                if next {
                    Button { listing = true } label: {
                        VStack(spacing: 0) {
                            strength(title, extra: extra)
                            modelTitle(item)
                        }.padding(.top, 8).frame(maxWidth: .infinity).contentShape(Rectangle())
                    }.accessibilityLabel("选择模型，\(item.name)，\(title)").accessibilityIdentifier("model.choose")
                } else {
                    strength(title, extra: extra)
                }
                Button { reset(item) } label: {
                    Image(systemName: "arrow.counterclockwise").font(.system(size: 16))
                        .foregroundStyle(LANStyle.muted)
                        .frame(width: next ? 40 : 34, height: next ? 40 : 34)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(next ? "重置为默认，跟随电脑" : "恢复默认推理强度")
                .accessibilityIdentifier("model.reset")
            }
            if !next {
                Button { listing = true } label: { modelTitle(item).frame(maxWidth: .infinity).contentShape(Rectangle()) }
                    .accessibilityIdentifier("model.choose")
            }
            if next && (effort == "ultra" || effort == "persistent") {
                Text("使用额度消耗更快").font(.system(size: 12)).foregroundStyle(LANStyle.muted)
                    .frame(height: 24).opacity(extra ? 1 : 0)
            }
            HStack(spacing: 0) {
                track(levels, index: index, title: title, extra: extra)
                if next { persistent(item, levels: levels, index: index, on: showing == "persistent") }
            }
            .padding(.leading, next ? 8 : 0).padding(.trailing, next ? 2 : 0)
        }
        .padding(.horizontal, next ? 4 : 12).padding(.top, next ? 1 : 4).padding(.bottom, next ? 3 : 6)
        .disabled(!canEdit)
    }

    private func modelTitle(_ item: Option) -> some View {
        HStack(spacing: 2) {
            Text(item.name).font(.system(size: 13)).lineLimit(1)
            Image(systemName: "chevron.right").font(.system(size: 10))
        }.foregroundStyle(LANStyle.muted).frame(height: next ? 18 : 22)
    }

    private func strength(_ label: String, extra: Bool) -> some View {
        Text(label).font(.system(size: next ? 14 : 16, weight: next ? .bold : .regular))
            .foregroundStyle(extra ? LANStyle.extra : LANStyle.level)
            .lineLimit(1).frame(maxWidth: .infinity).frame(height: next ? 22 : 34)
    }

    private func speedButton(_ item: Option, extra: Bool) -> some View {
        Button {
            if next {
                tip = "当前桌面接口不支持从手机调整速度，请在电脑上切换。"
            } else if item.priority {
                save(item, effort, speed: fast ? "default" : "priority")
            }
        } label: {
            Image(systemName: fast ? "bolt.fill" : "bolt")
                .font(.system(size: 17))
                .foregroundStyle(fast ? (extra ? LANStyle.extra : LANStyle.accent) : LANStyle.muted)
                .frame(width: next ? 40 : 34, height: next ? 40 : 34)
                .background(!next && fast ? LANStyle.border : .clear, in: RoundedRectangle(cornerRadius: 10))
                .contentShape(Rectangle())
        }
        .disabled(!next && !item.priority)
        .opacity(!next && !item.priority ? 0.35 : saving ? 0.55 : 1)
        .accessibilityLabel(!next && !item.priority ? "此模型未提供快速模式" : fast ? "快速模式" : "标准速度")
        .accessibilityHint(next ? "请在电脑上切换" : item.priority ? "点按调整速度，快速模式用量更多" : "")
        .accessibilityAddTraits(fast ? .isSelected : [])
        .accessibilityIdentifier("model.speed")
    }

    private func persistent(_ item: Option, levels: [String], index: Int, on: Bool) -> some View {
        let supported = item.efforts.contains("persistent")
        return Image(systemName: "infinity").font(.system(size: 14, weight: .semibold))
            .foregroundStyle(on ? Color(red: 0.545, green: 0.278, blue: 0.875) : Color(white: 0.28))
            .frame(width: 28, height: 28).background(Color.white, in: Circle())
            .frame(width: 40, height: 44).contentShape(Rectangle())
            .gesture(LongPressGesture(minimumDuration: 0.5).exclusively(before: TapGesture()).onEnded { gesture in
                guard supported else { tip = "当前桌面未提供 Persistent 选项，请在电脑上设置。"; return }
                switch gesture {
                case .first:
                    if effort != "persistent" { lastRegular = effort; save(item, "persistent") }
                case .second:
                    if effort == "persistent", levels.indices.contains(index) { save(item, levels[index]) }
                    else { tip = "继续按住即可启用 Persistent" }
                }
            })
            .accessibilityElement(children: .ignore)
            .accessibilityAddTraits(.isButton).accessibilityAddTraits(on ? .isSelected : [])
            .accessibilityLabel("Persistent").accessibilityHint("长按启用，轻点恢复普通强度")
            .accessibilityIdentifier("model.persistent")
            .accessibilityAction {
                if !supported { tip = "当前桌面未提供 Persistent 选项，请在电脑上设置。" }
                else if effort == "persistent", levels.indices.contains(index) { save(item, levels[index]) }
                else if effort != "persistent" { lastRegular = effort; save(item, "persistent") }
            }
    }

    private func track(_ levels: [String], index: Int, title: String, extra: Bool) -> some View {
        GeometryReader { bounds in
            let width = bounds.size.width
            EffortTrack(count: levels.count, index: preview ?? index, extra: extra, fast: fast)
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0)
                    .updating($preview) { event, value, _ in
                        value = Self.nearest(event.location.x, width: width, count: levels.count)
                    }
                    .onEnded { event in
                        commit(Self.nearest(event.location.x, width: width, count: levels.count), levels)
                    })
        }
        .frame(height: next ? 44 : 46)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("思考强度").accessibilityValue(title)
        .accessibilityHint("左右滑动调整").accessibilityIdentifier("model.effort")
        .accessibilityAdjustableAction { change in
            switch change {
            case .increment: commit(index + 1, levels)
            case .decrement: commit(index - 1, levels)
            @unknown default: break
            }
        }
        .focusable()
        .onKeyPress(.leftArrow) { commit(index - 1, levels); return .handled }
        .onKeyPress(.rightArrow) { commit(index + 1, levels); return .handled }
        .disabled(levels.isEmpty || (levels.count == 1 && levels.first == effort))
    }

    private static func nearest(_ x: CGFloat, width: CGFloat, count: Int) -> Int {
        let range = max(1, width - 28)
        let amount = min(1, max(0, (x - 14) / range))
        return Int((amount * CGFloat(max(0, count - 1))).rounded())
    }

    private func commit(_ index: Int, _ levels: [String]) {
        guard levels.indices.contains(index), let selected, levels[index] != effort else { return }
        save(selected, levels[index])
    }

    private func modelList(_ items: [Option]) -> some View {
        let rowHeight: CGFloat = next ? 42 : 36
        let room = max(44, maxHeight - (next ? 44 : 102))
        return VStack(alignment: .leading, spacing: 0) {
            Button("选择模型") { if selected != nil { listing = false } }
                .font(.system(size: 13)).foregroundStyle(LANStyle.muted)
                .padding(.leading, next ? 10 : 0).frame(height: next ? 34 : 20)
                .disabled(selected == nil)
            if !next {
                Text("默认").font(.system(size: 15)).padding(.top, 6)
                Text("推荐模型集").font(.system(size: 13)).foregroundStyle(LANStyle.muted)
                    .padding(.top, 2).padding(.bottom, 8)
            }
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(spacing: 0) {
                        ForEach(items) { item in
                            let current = item.id == model
                            Button { choose(item) } label: {
                                HStack {
                                    Text(item.name).font(.system(size: 15)).lineLimit(1)
                                    Spacer()
                                    if current { Image(systemName: "checkmark").font(.system(size: 15)) }
                                }
                                .frame(height: rowHeight).padding(.horizontal, next ? 11 : 0)
                                .contentShape(Rectangle())
                            }
                            .accessibilityIdentifier("model." + item.id)
                            .accessibilityAddTraits(current ? .isSelected : [])
                            .id(item.id)
                        }
                    }
                }
                .scrollBounceBehavior(.basedOnSize)
                .frame(height: min(CGFloat(items.count) * rowHeight, next ? room : min(room, maxHeight * 0.55)))
                .onAppear { if selected != nil { proxy.scrollTo(model, anchor: .center) } }
            }
        }
        .padding(.horizontal, next ? 5 : 14).padding(.top, next ? 5 : 10).padding(.bottom, next ? 5 : 12)
        .disabled(!canEdit)
    }

    private func choose(_ item: Option) {
        guard canEdit else { return }
        if item.id == model { listing = false; return }
        let preferred = next ? (item.id == desktopModel ? desktopEffort : effort) : nil
        guard let level = item.initial(preferred: preferred) else { tip = "电脑未提供此模型可用的强度"; return }
        lastRegular = nil
        save(item, level)
        listing = false
        if !next { close() }
    }

    private func reset(_ item: Option) {
        guard canEdit else { return }
        if next {
            store.models[scope] = nil
            model = desktopModel
            effort = desktopEffort
            lastRegular = nil
            if selected == nil { close() }
        } else if let level = item.defaultEffort, item.efforts.contains(level), level != effort {
            save(item, level)
        }
    }

    private func save(_ item: Option, _ level: String, speed: String? = nil) {
        guard canEdit, item.efforts.contains(level), !level.isEmpty else { return }
        tip = nil
        if next {
            model = item.id
            effort = level
            store.models[scope] = ModelChoice(model: item.id, effort: level, serviceTier: nil)
        } else {
            var fields = ["model": item.id, "effort": level]
            if let speed, item.priority { fields["serviceTier"] = speed }
            saving = true
            Task {
                defer { saving = false }
                if await store.control("model", thread: thread, scope: scope, fields: fields) {
                    model = item.id
                    effort = level
                    if let speed { fast = speed == "priority" }
                } else { tip = store.notices[scope] ?? "未能更新电脑设置。" }
            }
        }
    }
}

struct SkillPicker: View {
    let api: Gateway
    let scope: Scope
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @State private var skills = [Skill]()
    @State private var query = ""
    @State private var error: String?
    @State private var loading = true

    var body: some View {
        NavigationStack {
            List {
                if loading { ProgressView("读取电脑技能…") }
                else if let error { Text(error) }
                else if skills.isEmpty { Text("电脑未提供可用技能。") }
                ForEach(skills.filter { query.isEmpty || $0.name.localizedCaseInsensitiveContains(query) }) { skill in
                    Button {
                        store.skills[scope] = skill
                        dismiss()
                    } label: {
                        VStack(alignment: .leading, spacing: 5) {
                            Text(skill.name).foregroundStyle(LANStyle.foreground)
                            if let detail = skill.description {
                                Text(detail).font(.footnote).lineLimit(3).foregroundStyle(LANStyle.muted)
                            }
                        }
                    }
                }
            }
            .searchable(text: $query, prompt: "搜索技能")
            .navigationTitle("技能").navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("取消") { dismiss() } }
            .task {
                defer { loading = false }
                do { skills = try await api.skills(scope.thread) }
                catch { self.error = LANError.message(error) }
            }
        }
    }
}
