import SwiftUI

enum ChatCommand: String, CaseIterable, Identifiable {
    case model, skills, status, new, usage, queue, search, compact, sync, settings, help
    var id: String { rawValue }
    var text: String { "/" + rawValue }

    var title: String {
        switch self {
        case .model: return "选择模型和思考强度"
        case .skills: return "选择电脑上的技能"
        case .status: return "查看连接和会话状态"
        case .new: return "在当前项目新建聊天"
        case .usage: return "查看用量"
        case .queue: return "查看排队消息"
        case .search: return "定位对话"
        case .compact: return "压缩会话上下文"
        case .sync: return "重新同步会话"
        case .settings: return "打开设置"
        case .help: return "查看命令帮助"
        }
    }

    func available(_ thread: Conversation?, canCreate: Bool, active: Bool) -> Bool {
        switch self {
        case .model, .skills: return active && thread?.allows(rawValue) == true
        case .compact: return active && thread?.allows("compact") == true && thread?.activeTurnId.isEmpty == true
        case .new: return active && canCreate
        case .queue: return thread?.queuedMessages?.isEmpty == false || thread?.allows("queue") == true
        case .search: return thread?.turns.isEmpty == false
        default: return true
        }
    }
}

struct ChatCommands: View {
    let items: [ChatCommand]
    let select: (ChatCommand) -> Void
    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                ForEach(items) { command in
                    Button { select(command) } label: {
                        HStack {
                            Text(command.text).font(.system(.footnote, design: .monospaced).bold())
                            Text(command.title).font(.footnote).foregroundStyle(LANStyle.muted)
                            Spacer()
                            Image(systemName: "return").font(.caption)
                        }.padding(.horizontal, 14).frame(height: 43).contentShape(Rectangle())
                    }
                }
            }
        }
        .frame(height: CGFloat(min(items.count, 4)) * 43)
        .background(LANStyle.card, in: RoundedRectangle(cornerRadius: 16))
        .scrollBounceBehavior(.basedOnSize)
    }
}
