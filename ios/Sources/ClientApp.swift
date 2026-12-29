import SwiftUI

@main struct ClientApp: App {
    @StateObject private var store = Store()
    @AppStorage("appearance") private var appearance = "system"
    var body: some Scene {
        WindowGroup {
            ChatList().environmentObject(store).tint(LANStyle.accent)
                .preferredColorScheme(appearance == "dark" ? .dark : appearance == "light" ? .light : nil)
        }
    }
}

struct ChatList: View {
    @EnvironmentObject private var store: Store
    @State private var catalog = [Chat]()
    @State private var catalogOwner: Gateway?
    @State private var search = ""
    @State private var pairing = false
    @State private var error: String?
    @State private var loading = false
    @State private var removing: Computer?
    @State private var requestID = UUID()

    @State private var preferences = false
    @State private var creating = false
    @State private var canCreate = false
    @State private var path: [Chat] = []
    @State private var collapsed = Set<String>()
    @State private var lastOpened: Scope?

    var body: some View {
        NavigationStack(path: $path) {
            Group {
                if store.storageError {
                    ContentUnavailableView {
                        Label("钥匙串不可用", systemImage: "lock")
                    } actions: { Button("重新读取") { store.restore() } }
                } else if let api = store.api {
                    connected(api).id(ObjectIdentifier(api))
                        .task { await fetch(api) }
                        .onChange(of: api.fingerprint) { search = "" }
                        .refreshable { await fetch(api) }
                        .navigationDestination(for: Chat.self) { chat in
                            let scope = Scope(computer: api.fingerprint, thread: chat.id)
                            ConversationView(chat: chat, api: api, canCreate: canCreate) { new in
                                guard store.api === api else { return }
                                catalog.removeAll { $0.id == new.id }
                                catalog.insert(new, at: 0)
                                path = [new]
                            }.id(scope)
                                .onAppear { lastOpened = scope }
                        }
                } else {
                    introduction
                }
            }
            .foregroundStyle(LANStyle.foreground)
            .background((store.api == nil ? LANStyle.background : LANStyle.drawer).ignoresSafeArea())
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(.hidden, for: .navigationBar)
            #endif
        }
        .sheet(isPresented: $preferences) { Preferences() }
        .sheet(isPresented: $creating) {
            if let api = store.api, api === catalogOwner {
                CreateChat(api: api, chats: catalog, preferred: lastOpened?.computer == api.fingerprint ? lastOpened?.thread : nil) { new in
                    guard store.api === api else { return }
                    search = ""
                    catalog.removeAll { $0.id == new.id }
                    catalog.insert(new, at: 0)
                    path.append(new)
                }
            }
        }
        .sheet(isPresented: $pairing) { PairView() }
        .confirmationDialog("只从本机移除配对和草稿。可在电脑端另行撤销授权。",
                            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                            titleVisibility: .visible, presenting: removing) { device in
            Button("忘记电脑", role: .destructive) { catalog = []; store.forget(device) }
        }
    }

    private var introduction: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("连接你的电脑").font(.title.weight(.semibold))
                Text("在电脑端生成二维码，用手机扫码连接。")
                    .font(.subheadline).foregroundStyle(LANStyle.muted)
                VStack(alignment: .leading, spacing: 14) {
                    Button("添加电脑", systemImage: "qrcode.viewfinder") { pairing = true }
                        .buttonStyle(LANAction())
                    Text("支持扫码或粘贴配对信息").font(.footnote)
                        .foregroundStyle(LANStyle.muted).frame(maxWidth: .infinity)
                }
                .padding(16).background(LANStyle.card, in: RoundedRectangle(cornerRadius: 22))
                Label("连接方式", systemImage: "network").font(.subheadline.weight(.medium))
                    .padding(.top, 6)
                Text("请让手机与电脑接入同一局域网，或使用已连接的 EasyTier 网络。")
                    .font(.subheadline).foregroundStyle(LANStyle.muted).lineSpacing(4)
            }.padding(20)
        }
    }

    private struct Folder: Identifiable {
        let id: String
        let name: String
        var chats: [Chat]
    }

    private func folders(_ api: Gateway) -> [Folder] {
        guard catalogOwner === api else { return [] }
        let query = search.trimmingCharacters(in: .whitespacesAndNewlines)
        var seen = [String: Int]()
        var groups = [Folder]()
        for chat in catalog {
            let label = chat.groupName.flatMap { $0.isEmpty ? nil : $0 } ?? "其他会话"
            guard query.isEmpty || label.localizedCaseInsensitiveContains(query) ||
                    chat.name.localizedCaseInsensitiveContains(query) else { continue }
            let key = chat.groupId ?? label
            if let index = seen[key] { groups[index].chats.append(chat) }
            else {
                seen[key] = groups.count
                groups.append(Folder(id: key, name: label, chats: [chat]))
            }
        }
        return groups
    }

    private func connected(_ api: Gateway) -> some View {
        let groups = folders(api)
        return VStack(spacing: 0) {
            HStack {
                Text("Codex").font(.title2.bold()).accessibilityAddTraits(.isHeader)
                Spacer()
                if canCreate && catalogOwner === api && !catalog.isEmpty {
                    Button("新建聊天", systemImage: "square.and.pencil") { creating = true }
                        .labelStyle(.iconOnly).frame(width: 44, height: 44).accessibilityIdentifier("chat.new")
                }
                Button("重新同步", systemImage: "arrow.clockwise") {
                    Task { await fetch(api) }
                }.labelStyle(.iconOnly).frame(width: 44, height: 44).disabled(loading)
            }.padding(.horizontal, 20)
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass").foregroundStyle(LANStyle.muted)
                TextField("搜索会话", text: $search).textFieldStyle(.plain).font(.subheadline)
                if !search.isEmpty {
                    Button("清空", systemImage: "xmark.circle.fill") { search = "" }
                        .labelStyle(.iconOnly).foregroundStyle(LANStyle.muted)
                }
            }
            .padding(.horizontal, 14).frame(minHeight: 48)
            .background(LANStyle.field, in: RoundedRectangle(cornerRadius: 13))
            .padding(.horizontal, 14).padding(.vertical, 10)
            ScrollView {
                LazyVStack(spacing: 0) {
                    if let error {
                        Text(error).foregroundStyle(LANStyle.muted)
                        Button("重新连接") { Task { await fetch(api) } }.padding()
                    } else if loading && catalog.isEmpty {
                        ProgressView("读取聊天…")
                    } else if groups.isEmpty {
                        Text(catalog.isEmpty ? "电脑还没有可查看的聊天。" : "没有匹配的会话")
                            .foregroundStyle(LANStyle.muted).padding(.vertical)
                    }
                    ForEach(groups) { folder in
                        contents(of: folder, api: api)
                    }
                }.padding(.horizontal, 14)
            }
            .scrollDismissesKeyboard(.interactively)
            Divider()
            if let current = store.computer {
                HStack {
                    computerMenu(current)
                    Button("设置", systemImage: "gearshape") { preferences = true }
                        .labelStyle(.iconOnly).frame(width: 44, height: 44)
                        .accessibilityIdentifier("chat.settings")
                }.padding(.horizontal, 22)
            }
        }.buttonStyle(.plain)
    }

    @ViewBuilder
    private func contents(of folder: Folder, api: Gateway) -> some View {
        let key = api.fingerprint + ":" + folder.id
        let open = !collapsed.contains(key) || !search.isEmpty
        Button {
            if open { collapsed.insert(key) } else { collapsed.remove(key) }
        } label: {
            HStack(spacing: 10) {
                Image(systemName: folder.id == "pinned" ? "pin" : "folder").frame(width: 21)
                Text(folder.name).lineLimit(1)
                Spacer()
                Text(String(folder.chats.count)).font(.caption)
                Image(systemName: open ? "chevron.down" : "chevron.right").font(.caption)
            }.font(.subheadline).foregroundStyle(LANStyle.muted)
                .padding(.horizontal, 9).frame(minHeight: 48).contentShape(Rectangle())
        }.disabled(!search.isEmpty)
        .accessibilityIdentifier("folder." + folder.id)
        if open {
            ForEach(folder.chats) { chat in
                let selected = lastOpened == Scope(computer: api.fingerprint, thread: chat.id)
                NavigationLink(value: chat) {
                    HStack {
                        Text(chat.name).font(.subheadline).lineLimit(1)
                        Spacer()
                        if chat.ready == true { Circle().fill(LANStyle.live).frame(width: 6, height: 6) }
                    }
                    .padding(.leading, 40).padding(.trailing, 10).frame(minHeight: 46)
                    .background(selected ? LANStyle.selected : .clear, in: RoundedRectangle(cornerRadius: 11))
                    .contentShape(Rectangle())
                }.accessibilityIdentifier("chat." + chat.id)
            }
        }
    }

    private func computerMenu(_ current: Computer) -> some View {
        Menu {
            ForEach(store.vault.computers) { device in
                Button {
                    catalog = []
                    search = ""
                    store.choose(device)
                } label: {
                    Label("\(device.name) · \(device.address.host ?? "")",
                          systemImage: current.id == device.id ? "checkmark" : "desktopcomputer")
                }
            }
            Divider()
            Button("添加电脑", systemImage: "plus") { pairing = true }
            Button("忘记当前电脑", systemImage: "trash", role: .destructive) { removing = current }
                .disabled(store.vault.pending.contains { $0.scope.computer == current.id })
        } label: {
            HStack(spacing: 12) {
                Image(systemName: "desktopcomputer").foregroundStyle(LANStyle.muted)
                Text(current.name).font(.subheadline).lineLimit(1)
                Spacer()
                Image(systemName: "chevron.up.chevron.down").font(.caption)
            }.frame(minHeight: 56).contentShape(Rectangle())
        }
        .accessibilityLabel("切换或添加电脑，" + current.name).disabled(!store.busy.isEmpty)
    }

    private func fetch(_ api: Gateway) async {
        let request = UUID()
        requestID = request
        loading = true
        error = nil
        defer { if request == requestID { loading = false } }
        do {
            let rows = try await api.catalog()
            guard !Task.isCancelled, api === store.api, request == requestID else { return }
            catalogOwner = api
            catalog = rows.threads
            canCreate = rows.canCreateThreads == true
        } catch {
            if !Task.isCancelled, api === store.api, request == requestID { self.error = LANError.message(error) }
        }
    }
}

struct CreateChat: View {
    let api: Gateway
    let chats: [Chat]
    let preferred: String?
    let created: (Chat) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var base = ""
    @State private var name = ""
    @State private var saving = false
    @State private var failure: String?
    @State private var key = UUID().uuidString

    var body: some View {
        NavigationStack {
            Form {
                Section("沿用已有聊天的项目目录") {
                    Picker("选择聊天", selection: $base) {
                        ForEach(chats) { chat in
                            Text([chat.groupName, chat.name].compactMap { $0 }.joined(separator: " · ")).tag(chat.id)
                        }
                    }.pickerStyle(.navigationLink)
                }
                Section("聊天名称") {
                    TextField("留空自动命名", text: $name)
                    if name.utf16.count > 80 { Text("名称最多 80 个字符").foregroundStyle(.red) }
                }
                if let failure { Text(failure).foregroundStyle(.red) }
                if saving { ProgressView("正在创建…") }
            }
            .disabled(saving)
            .navigationTitle("新建聊天").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() }.disabled(saving) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("创建") { create() }.disabled(saving || base.isEmpty || name.utf16.count > 80)
                        .accessibilityIdentifier("chat.create")
                }
            }
            .interactiveDismissDisabled(saving)
            .onAppear { base = chats.first(where: { $0.id == preferred })?.id ?? chats.first?.id ?? "" }
            .onChange(of: [base, name]) { key = UUID().uuidString; failure = nil }
        }
    }

    private func create() {
        guard let parent = chats.first(where: { $0.id == base }) else { return }
        saving = true
        Task {
            defer { saving = false }
            do {
                let chat = try await api.create(base: base, name: name, key: key)
                dismiss()
                created(Chat(id: chat.id, name: chat.name, groupName: chat.groupName ?? parent.groupName,
                             groupId: chat.groupId ?? parent.groupId, ready: chat.ready))
            } catch {
                failure = LANError.message(error) + " 如连接中断，请先刷新列表核对是否已创建。"
            }
        }
    }
}
