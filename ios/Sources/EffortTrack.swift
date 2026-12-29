import SwiftUI

// Geometry and colors mirror Android's EffortSlider. The system accessibility
// and keyboard actions live on the 44-point hit area around this drawing.
struct EffortTrack: View {
    let count, index: Int
    let extra, fast: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var phase

    var body: some View {
        let animate = extra && !reduceMotion && phase == .active
        TimelineView(.animation(minimumInterval: 1 / 30, paused: !animate)) { frame in
            Canvas { context, size in
                let mid = size.height / 2
                let left: CGFloat = 14
                let spacing = max(1, size.width - 2 * left) / CGFloat(max(1, count - 1))
                let x = count <= 1 ? size.width / 2 : left + CGFloat(index) * spacing
                let rect = CGRect(x: 0, y: mid - 12, width: size.width, height: 24)
                let track = Path(roundedRect: rect, cornerRadius: 12)
                context.fill(track, with: .color(LANStyle.track))
                var fill = context
                fill.clip(to: Path(CGRect(x: 0, y: 0, width: x, height: size.height)))
                if extra {
                    let gradient = Gradient(colors: [Color(red: 0, green: 0.306, blue: 0.914),
                        Color(red: 0.345, green: 0.286, blue: 0.929),
                        Color(red: 0.627, green: 0.396, blue: 0.984),
                        Color(red: 0.714, green: 0.482, blue: 1)])
                    fill.fill(track, with: .linearGradient(gradient, startPoint: .zero, endPoint: CGPoint(x: size.width, y: 0)))
                    let period = fast ? 1.4 : 2.6
                    let time = animate ? frame.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: period) / period : 0
                    for i in 0..<20 {
                        let u = (Double(i) * 0.173 + time * (fast ? 1.4 : 0.7)).truncatingRemainder(dividingBy: 1)
                        let px = 12 + u * (size.width - 24)
                        let py = mid + sin(Double(i) * 17.3) * 7
                        let opacity = 0.35 + 0.65 * abs(sin(Double(i) * 2.7 + time * .pi * 2))
                        let radius: CGFloat = i % 5 == 0 ? 1.2 : 0.65
                        fill.fill(dot(px, py, radius), with: .color(.white.opacity(0.82 * opacity)))
                    }
                } else {
                    fill.fill(track, with: .color(Color(red: 0.278, green: 0.588, blue: 1)))
                }
                for i in 0..<count where !extra || i > index {
                    let point = count <= 1 ? x : left + spacing * CGFloat(i)
                    let color = i <= index ? Color.white.opacity(0.44) : Color(white: 0.58)
                    context.fill(dot(point, mid, 2), with: .color(color))
                }
                context.fill(dot(x, mid + 0.5, 14.6), with: .color(.black.opacity(0.15)))
                context.fill(dot(x, mid, 14), with: .color(.white))
            }
        }
    }

    private func dot(_ x: CGFloat, _ y: CGFloat, _ radius: CGFloat) -> Path {
        Path(ellipseIn: CGRect(x: x - radius, y: y - radius, width: 2 * radius, height: 2 * radius))
    }
}
