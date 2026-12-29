import ActivityKit
import Foundation

// Never put prompts, computer names or chat titles on the lock screen.
struct RunningAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        let stage: Stage
        let started: Date
    }
    enum Stage: String, Codable {
        case working, approval, input, complete, failed, stopped
        var label: String {
            switch self {
            case .working: return "正在运行"
            case .approval: return "等待审批"
            case .input: return "等待输入"
            case .complete: return "任务已完成"
            case .failed: return "任务未完成"
            case .stopped: return "已停止"
            }
        }
        var icon: String {
            switch self {
            case .working: return "chevron.left.forwardslash.chevron.right"
            case .approval: return "checkmark.shield"
            case .input: return "bubble.left"
            case .complete: return "checkmark.circle"
            case .failed: return "exclamationmark.circle"
            case .stopped: return "stop.circle"
            }
        }
        var ongoing: Bool { self == .working || self == .input || self == .approval }
    }
}
