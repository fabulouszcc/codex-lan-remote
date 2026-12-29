import SwiftUI

struct Preferences: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @AppStorage("appearance") private var appearance = "system"
    @State private var usage: Usage?
    @State private var failure: String?
    @State private var revision = 0

    var body: some View {
        NavigationStack {
            Form {
                if let computer = store.computer {
                    Section("当前电脑") {
                        Label(computer.name, systemImage: "desktopcomputer")
                        LabeledContent("连接地址", value: computer.address.host ?? "")
                    }
                    Section {
                        NavigationLink {
                            NetworkSettings(computer: computer)
                        } label: {
                            LabeledContent("连接方式", value: computer.viaET == true ? "内置 ET" : "局域网直连")
                        }.accessibilityIdentifier("settings.network")
                    }
                    Section("剩余额度") {
                        if let usage {
                            if let primary = usage.primary { window(primary, name: "当前时段") }
                            if let secondary = usage.secondary { window(secondary, name: "长期额度") }
                            if usage.primary == nil && usage.secondary == nil {
                                Text("电脑暂未返回额度").foregroundStyle(LANStyle.muted)
                            }
                            if usage.stale == true { Text("上次同步的数据").font(.caption) }
                        } else if let failure {
                            Text(failure).foregroundStyle(LANStyle.muted)
                        } else {
                            ProgressView()
                        }
                        Button("刷新额度", systemImage: "arrow.clockwise") { revision += 1 }
                    }
                }
                Section("外观") {
                    Picker("显示模式", selection: $appearance) {
                        Text("跟随系统").tag("system")
                        Text("浅色").tag("light")
                        Text("深色").tag("dark")
                    }
                }
                ReminderPreferences()
            }
            .navigationTitle("设置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("完成") { dismiss() } }
            .task(id: revision) {
                guard let api = store.api else { return }
                failure = nil
                usage = nil
                do { usage = try await api.usage() }
                catch { if !Task.isCancelled { failure = LANError.message(error) } }
            }
        }
    }

    private func window(_ window: Usage.Window, name: String) -> some View {
        let minutes = window.windowDurationMins
        let label = minutes == 10080 ? "每周" : minutes == 300 ? "5 小时" : name
        return VStack(alignment: .leading, spacing: 8) {
            LabeledContent(label, value: "\(Int(window.remainingPercent))%")
            ProgressView(value: window.remainingPercent, total: 100)
            if let reset = window.resetsAt {
                let date = Date(timeIntervalSince1970: reset)
                Text("重置于 \(date.formatted(date: .abbreviated, time: .shortened))")
                    .font(.caption).foregroundStyle(LANStyle.muted)
            }
        }
    }
}
