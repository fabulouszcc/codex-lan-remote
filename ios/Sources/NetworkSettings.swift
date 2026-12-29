import SwiftUI

struct NetworkSettings: View {
    let computer: Computer
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @State private var lan: String
    @State private var et: String
    @State private var viaET: Bool
    @State private var network: ETNetwork
    @State private var error: String?
    @State private var saving = false

    init(computer: Computer) {
        self.computer = computer
        func text(_ value: URL?) -> String { value?.absoluteString.replacingOccurrences(of: "https://", with: "") ?? "" }
        _lan = State(initialValue: text(computer.lanAddress ?? (computer.viaET == true ? nil : computer.address)))
        _et = State(initialValue: text(computer.etAddress ?? computer.address))
        _network = State(initialValue: computer.network ?? ETNetwork())
        _viaET = State(initialValue: computer.viaET == true)
    }

    var body: some View {
        Form {
            Section {
                Picker("连接方式", selection: $viaET) {
                    Text("局域网直连").tag(false)
                    Text("内置 ET").tag(true)
                }.pickerStyle(.segmented)
            } footer: {
                Text(viaET ? "仅转发这台电脑的聊天流量，不占用系统 VPN。" : "可使用同一局域网，或手机已经加入的虚拟网络。")
            }
            Section(viaET ? "电脑虚拟地址" : "电脑地址") {
                TextField("IPv4 地址和端口", text: viaET ? $et : $lan)
                    .keyboardType(.numbersAndPunctuation)
            }
            if viaET {
                if ETLink.supported {
                    Section("EasyTier 组网") {
                        TextField("组网名称", text: $network.name)
                        SecureField("组网密码", text: $network.secret)
                        DisclosureGroup("高级设置") {
                            TextField("组网节点，每行一个", text: $network.peers, axis: .vertical)
                            Button("使用官方节点") { network.peers = ETNetwork().peers }
                            Toggle("自动分配虚拟地址", isOn: Binding(
                                get: { network.cidr == nil },
                                set: { network.dhcp = $0; network.cidr = $0 ? nil : ""; network.networkCidr = nil }))
                            if network.cidr != nil {
                                TextField("手机虚拟地址，如 10.90.0.2/24", text: Binding(
                                    get: { network.cidr ?? "" }, set: { network.cidr = $0 }))
                            }
                        }
                    }
                } else {
                    Text("此构建未包含内置 ET。已入网可直接填写电脑虚拟地址。")
                }
            }
            Section {
                Button(saving ? "正在验证…" : "验证并切换") {
                    saving = true
                    error = nil
                    Task {
                        defer { saving = false }
                        do {
                            let address = try ETNetwork.endpoint(viaET ? et : lan)
                            try await store.reconnect(computer, address: address,
                                                      network: viaET ? network.validated(address) : nil)
                            dismiss()
                        } catch { self.error = LANError.message(error) }
                    }
                }.disabled(viaET && !ETLink.supported)
                if let error { Text(error).foregroundStyle(.red) }
            } footer: { Text("只更改 \(computer.name) 的连接，验证失败会保留当前设置。") }
        }
        .autocorrectionDisabled().textInputAutocapitalization(.never)
        .navigationTitle("连接方式").navigationBarTitleDisplayMode(.inline)
        .disabled(saving).interactiveDismissDisabled(saving)
    }
}
