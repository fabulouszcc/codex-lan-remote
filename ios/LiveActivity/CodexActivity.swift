import ActivityKit
import SwiftUI
import WidgetKit

@main struct CodexActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RunningAttributes.self) { context in
            HStack(spacing: 14) {
                symbol(context).font(.title3)
                VStack(alignment: .leading, spacing: 4) {
                    Text("Codex LAN").font(.headline)
                    label(context).font(.subheadline).foregroundStyle(.secondary)
                }
                Spacer()
                timer(context)
            }
            .padding(16)
            .activityBackgroundTint(Color(white: 0.12))
            .foregroundStyle(.white)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    HStack { symbol(context); Text("Codex LAN") }.font(.headline)
                }
                DynamicIslandExpandedRegion(.trailing) { timer(context) }
                DynamicIslandExpandedRegion(.bottom) {
                    label(context).font(.callout).frame(maxWidth: .infinity, alignment: .leading)
                }
            } compactLeading: {
                symbol(context)
            } compactTrailing: {
                if !context.isStale && context.state.stage == .working { timer(context) }
                else { label(context).font(.caption2).lineLimit(1).minimumScaleFactor(0.8) }
            } minimal: {
                symbol(context)
            }
        }
    }

    private func symbol(_ context: ActivityViewContext<RunningAttributes>) -> some View {
        Image(systemName: context.isStale ? "arrow.clockwise" : context.state.stage.icon)
            .foregroundStyle(context.isStale ? .gray : context.state.stage == .working ? .mint : .orange)
    }

    private func label(_ context: ActivityViewContext<RunningAttributes>) -> Text {
        Text(context.isStale ? "待同步" : context.state.stage.label)
    }

    @ViewBuilder private func timer(_ context: ActivityViewContext<RunningAttributes>) -> some View {
        if !context.isStale && context.state.stage == .working {
            Text(context.state.started, style: .timer).monospacedDigit().font(.caption)
                .lineLimit(1).minimumScaleFactor(0.75).frame(width: 58)
        }
    }
}
