import SwiftUI

// These colors mirror UiPalette, ChatFolders and ConversationViews on Android.
enum LANStyle {
    private static func color(_ dark: UInt32, _ light: UInt32) -> Color {
        #if os(iOS)
        Color(uiColor: UIColor { traits in
            let rgb = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(red: CGFloat(rgb >> 16) / 255, green: CGFloat((rgb >> 8) & 255) / 255,
                           blue: CGFloat(rgb & 255) / 255, alpha: 1)
        })
        #else
        Color(nsColor: NSColor(name: nil) { appearance in
            let rgb = appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua ? dark : light
            return NSColor(srgbRed: CGFloat(rgb >> 16) / 255, green: CGFloat((rgb >> 8) & 255) / 255,
                           blue: CGFloat(rgb & 255) / 255, alpha: 1)
        })
        #endif
    }
    static let modelMenu = color(0x2d2b2b, 0xffffff)
    static let legacyMenu = color(0x2a2a2a, 0xffffff)
    static let menuBorder = color(0x414041, 0xdddddd)
    static let level = color(0x76b4ff, 0x1267c5)
    static let extra = color(0xb47bff, 0x7936c7)
    static let track = color(0x464546, 0xe7e7ea)
    static let background = color(0x181818, 0xffffff)
    static let foreground = color(0xf3f3f3, 0x202020)
    static let muted = color(0xaaa9ad, 0x66666b)
    static let accent = color(0x96bcff, 0x185abb)
    static let effort = color(0xcaa7ff, 0x7642bd)
    static let bubble = color(0x1a4075, 0xdceaff)
    static let prompt = color(0xf5f8ff, 0x122b4d)
    static let composer = color(0x333333, 0xffffff)
    static let border = color(0x3b3b3b, 0xdcdcdc)
    static let drawer = color(0x202020, 0xfafafa)
    static let selected = color(0x363636, 0xe9e9eb)
    static let card = color(0x1c1c1c, 0xf3f3f5)
    static let field = color(0x2d2d2d, 0xededed)
    static let live = color(0x38ad78, 0x22855c)
}

struct LANAction: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    var primary = true
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.medium))
            .foregroundStyle(primary ? LANStyle.background : LANStyle.foreground)
            .padding(.horizontal, 12)
            .frame(maxWidth: .infinity, minHeight: 48)
            .background(primary ? LANStyle.accent : LANStyle.field, in: RoundedRectangle(cornerRadius: 16))
            .opacity(enabled ? (configuration.isPressed ? 0.74 : 1) : 0.45)
    }
}
