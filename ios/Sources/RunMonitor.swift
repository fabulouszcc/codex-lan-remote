import ActivityKit
import SwiftUI
import UserNotifications

struct ReminderPreferences: View {
    @AppStorage("turnAlerts") private var alerts = false
    @AppStorage("liveActivity") private var activity = false
    @State private var denied = false
    @State private var requesting = false

    var body: some View {
        Section {
            Toggle("完成、输入与审批提醒", isOn: Binding(get: { alerts }, set: enable))
                .disabled(requesting)
            if denied {
                Button("在系统设置中允许通知") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
            }
            if ActivityAuthorizationInfo().areActivitiesEnabled {
                Toggle("锁屏与灵动岛实时活动", isOn: $activity)
                    .accessibilityIdentifier("settings.activity")
            } else { Text("系统当前未启用实时活动。").font(.footnote) }
        } header: { Text("任务提醒") }
        footer: {
            Text("只展示任务状态。切到后台后，会在系统允许的短时间内继续核对当前任务。挂起后需重新打开 App 才能同步。")
        }
    }

    private func enable(_ value: Bool) {
        if !value { alerts = false; return }
        requesting = true
        Task {
            alerts = (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])) == true
            denied = !alerts
            requesting = false
        }
    }
}

@MainActor final class RunMonitor: ObservableObject {
    typealias Stage = RunningAttributes.Stage
    private var activity: Activity<RunningAttributes>?
    private var task: Task<Void, Never>?
    private var background = UIBackgroundTaskIdentifier.invalid
    private var turn: String?
    private var start = Date()
    private var stage: Stage?
    var observedVersion: Int?
    private var lastActivityWrite: ContinuousClock.Instant?
    private var enabled: Bool { UserDefaults.standard.bool(forKey: "liveActivity") }
    private var alerts: Bool { UserDefaults.standard.bool(forKey: "turnAlerts") }

    func observe(_ thread: Conversation, connected: Bool, inBackground: Bool = false) async {
        guard connected, thread.live else { return }
        let next: Stage
        if !thread.activeTurnId.isEmpty {
            if turn != thread.activeTurnId {
                if inBackground { return }
                await end()
                turn = thread.activeTurnId
                let ms = thread.activity?.startedAtMs ?? thread.turns.last?.startedAtMs
                start = ms.map { Date(timeIntervalSince1970: $0 / 1000) } ?? Date()
                stage = nil
            }
            next = thread.approvals?.isEmpty == false ? .approval : thread.waiting ? .input : .working
        } else if let turn, let result = thread.turns.last(where: { $0.id == turn }) {
            switch result.status {
            case "completed": next = .complete
            case "failed": next = .failed
            case "interrupted", "cancelled", "canceled": next = .stopped
            default: return
            }
        } else { return }
        guard !Task.isCancelled else { return }
        let changed = stage != nil && stage != next
        if next.ongoing, stage == next, enabled, let lastActivityWrite,
           lastActivityWrite.duration(to: .now) < .seconds(20) { return }
        stage = next
        let content = ActivityContent(state: RunningAttributes.ContentState(stage: next, started: start),
                                      staleDate: next.ongoing ? Date().addingTimeInterval(55) : nil)
        if !enabled || !next.ongoing {
            await end(next.ongoing ? nil : content)
        } else if let activity {
            lastActivityWrite = .now
            await activity.update(content)
        } else if !inBackground, ActivityAuthorizationInfo().areActivitiesEnabled {
            for previous in Activity<RunningAttributes>.activities {
                await previous.end(nil, dismissalPolicy: .immediate)
            }
            guard !Task.isCancelled else { return }
            activity = try? Activity.request(attributes: RunningAttributes(), content: content)
            lastActivityWrite = .now
        }
        if changed && inBackground && !Task.isCancelled && alerts && next != .working {
            let body = UNMutableNotificationContent()
            body.title = "Codex LAN"
            body.body = next.label
            body.sound = .default
            let request = UNNotificationRequest(identifier: UUID().uuidString, content: body, trigger: nil)
            try? await UNUserNotificationCenter.current().add(request)
        }
        if !next.ongoing { turn = nil; stage = nil }
    }

    // Finish one outstanding read with bounded background time. There is no
    // background mode, network keepalive, select, command, or fabricated timer.
    func finishRead(api: Gateway, chat: String) {
        stopRead()
        guard turn != nil, enabled || alerts, let version = observedVersion else { return }
        background = UIApplication.shared.beginBackgroundTask(withName: "Codex LAN 状态同步") { [weak self] in
            self?.stopRead()
        }
        guard background != .invalid else { return }
        task = Task {
            defer { if !Task.isCancelled { stopRead() } }
            guard let snapshot = try? await api.state(after: version), !Task.isCancelled,
                  let thread = try? snapshot.selected(chat) else { return }
            await observe(thread, connected: snapshot.desktopConnected, inBackground: true)
        }
    }

    func stopRead() {
        task?.cancel()
        task = nil
        if background != .invalid {
            UIApplication.shared.endBackgroundTask(background)
            background = .invalid
        }
    }

    func close() {
        stopRead()
        turn = nil
        stage = nil
        Task { await end() }
    }

    private func end(_ content: ActivityContent<RunningAttributes.ContentState>? = nil) async {
        let previous = activity
        activity = nil
        lastActivityWrite = nil
        await previous?.end(content, dismissalPolicy: content == nil ? .immediate : .after(Date().addingTimeInterval(20)))
    }
}
