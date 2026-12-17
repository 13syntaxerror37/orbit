import SwiftUI
import UIKit

extension UIColor {
    fileprivate convenience init(hex: UInt32, alpha: CGFloat = 1) {
        self.init(red: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255,
                  blue: CGFloat(hex & 0xFF) / 255, alpha: alpha)
    }
    /// Light/dark pair that follows the system appearance.
    fileprivate static func dyn(_ light: UIColor, _ dark: UIColor) -> UIColor {
        UIColor(dynamicProvider: { (t: UITraitCollection) -> UIColor in t.userInterfaceStyle == .dark ? dark : light })
    }
}

/// Calm, minimal palette from the website mockups (design/mockups/DESIGN-SPEC.md):
/// one teal accent, white (light) or near-black (dark) screens, red only for SOS.
enum OrbitStyle {
    // Colour tokens (light / dark).
    static let screen = Color(uiColor: .dyn(UIColor(hex: 0xFFFFFF), UIColor(hex: 0x0E1013)))
    static let screen2 = Color(uiColor: .dyn(UIColor(hex: 0xF3F5F7), UIColor(hex: 0x181B20)))
    static let ink = Color(uiColor: .dyn(UIColor(hex: 0x0D1015), UIColor(hex: 0xEEF0F3)))
    static let ink2 = Color(uiColor: .dyn(UIColor(hex: 0x4A5260), UIColor(hex: 0xA4ABB6)))
    static let ink3 = Color(uiColor: .dyn(UIColor(hex: 0x8A93A0), UIColor(hex: 0x6A7280)))
    static let line = Color(uiColor: .dyn(UIColor(hex: 0x0D1015, alpha: 0.08), UIColor(white: 1, alpha: 0.08)))
    static let line2 = Color(uiColor: .dyn(UIColor(hex: 0x0D1015, alpha: 0.14), UIColor(white: 1, alpha: 0.14)))
    static let accentUI = UIColor.dyn(UIColor(hex: 0x0F9D8A), UIColor(hex: 0x3CC7B0))
    static let accent = Color(uiColor: accentUI)
    static let accentInk = Color(uiColor: .dyn(UIColor(hex: 0x0B7C6D), UIColor(hex: 0x7BE3D1)))
    static let accentSoft = Color(uiColor: .dyn(UIColor(hex: 0xD7F3EE), UIColor(hex: 0x3CC7B0, alpha: 0.14)))
    static let glass = Color(uiColor: .dyn(UIColor(white: 1, alpha: 0.66), UIColor(hex: 0x121519, alpha: 0.62)))
    static let mapLand = Color(uiColor: .dyn(UIColor(hex: 0xEEF1EC), UIColor(hex: 0x171B20)))
    static let sos = Color(uiColor: UIColor(hex: 0xE5484D))
    static let amber = Color(uiColor: UIColor(hex: 0xF59E0B))
    static let indigo = Color(uiColor: UIColor(hex: 0x5B6CFF))
    static let paused = Color(uiColor: UIColor(hex: 0x8A8F98))
    /// Tiles and other filled shapes (kept for older call sites).
    static let card = screen2

    static let avatarColors: [UIColor] = [
        UIColor(hex: 0x0F9D8A), UIColor(hex: 0x5B6CFF), UIColor(hex: 0xF59E0B), UIColor(hex: 0xEC4899),
        UIColor(hex: 0x8B5CF6), UIColor(hex: 0x10B981), UIColor(hex: 0x3B82F6), UIColor(hex: 0xEF6C4D),
    ]

    /// Stable color per member id (same as Android).
    static func uiColor(for id: String) -> UIColor {
        var h: Int32 = 0
        for u in id.utf16 { h = h &* 31 &+ Int32(u) }   // Java String.hashCode
        return avatarColors[Int(h & 0x7fffffff) % avatarColors.count]
    }

    static func initials(_ name: String) -> String {
        let parts = name.split(whereSeparator: { $0.isWhitespace }).prefix(2)
        let s = parts.compactMap { $0.first.map { String($0).uppercased() } }.joined()
        return s.isEmpty ? "?" : s
    }

    private static var pinCache: [String: UIImage] = [:]

    /// Round map pin with initials: 50 pt circle, 3 pt white ring, shadow 0 6 14 black 30 %.
    /// Your own pin (`mine`) also gets two soft rings in its colour.
    static func pin(id: String, name: String, sos: Bool, paused: Bool, mine: Bool = false) -> UIImage {
        let color = sos ? UIColor(OrbitStyle.sos) : paused ? UIColor(OrbitStyle.paused) : uiColor(for: id)
        let text = initials(name)
        let key = "\(color.description)|\(text)|\(mine)"
        if let img = pinCache[key] { return img }
        let full: CGFloat = mine ? 108 : 94
        let size = CGSize(width: full, height: full)
        let img = UIGraphicsImageRenderer(size: size).image { ctx in
            let c = ctx.cgContext
            let mid = full / 2
            func circle(_ r: CGFloat) -> CGRect { CGRect(x: mid - r, y: mid - r, width: 2 * r, height: 2 * r) }
            if mine {
                color.withAlphaComponent(0.12).setFill(); c.fillEllipse(in: circle(54))
                color.withAlphaComponent(0.22).setFill(); c.fillEllipse(in: circle(39))
            }
            c.setShadow(offset: CGSize(width: 0, height: 6), blur: 14, color: UIColor.black.withAlphaComponent(0.30).cgColor)
            UIColor.white.setFill()
            c.fillEllipse(in: circle(25))
            c.setShadow(offset: .zero, blur: 0)
            color.setFill()
            c.fillEllipse(in: circle(22))
            let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 13, weight: .bold), .foregroundColor: UIColor.white]
            let ts = (text as NSString).size(withAttributes: attrs)
            (text as NSString).draw(at: CGPoint(x: mid - ts.width / 2, y: mid - ts.height / 2), withAttributes: attrs)
        }
        pinCache[key] = img
        return img
    }
}

/// Type scale from the spec (pt).
extension Font {
    static let orbitScreenTitle = Font.system(size: 26, weight: .bold)
    static let orbitSheetTitle = Font.system(size: 21, weight: .bold)
    static let orbitRowTitle = Font.system(size: 17, weight: .bold)
    static let orbitBody = Font.system(size: 14.5)
    static let orbitCaption = Font.system(size: 13.5)
    static let orbitChip = Font.system(size: 14, weight: .semibold)
    static let orbitAccessory = Font.system(size: 13, weight: .semibold)
    static let orbitTag = Font.system(size: 12, weight: .semibold)
    static let orbitButton = Font.system(size: 16, weight: .semibold)
    static let orbitStatus = Font.system(size: 25, weight: .bold).monospacedDigit()
}

/// Primary button: full width, 52 tall, capsule, accent, white label.
struct PillButtonStyle: ButtonStyle {
    var color: Color = OrbitStyle.accent
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.orbitButton)
            .foregroundStyle(enabled ? Color.white : OrbitStyle.ink3)
            .frame(maxWidth: .infinity, minHeight: 52)
            .background(Capsule().fill(enabled ? color.opacity(configuration.isPressed ? 0.8 : 1) : OrbitStyle.screen2))
    }
}

/// Secondary button: same shape on screen-2 with ink label.
struct SecondaryButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.orbitButton)
            .foregroundStyle(enabled ? OrbitStyle.ink : OrbitStyle.ink3)
            .frame(maxWidth: .infinity, minHeight: 52)
            .background(Capsule().fill(OrbitStyle.screen2.opacity(configuration.isPressed ? 0.7 : 1)))
    }
}

/// Danger button: same shape, sos at 14 %, sos label.
struct DangerButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.orbitButton)
            .foregroundStyle(OrbitStyle.sos)
            .frame(maxWidth: .infinity, minHeight: 52)
            .background(Capsule().fill(OrbitStyle.sos.opacity(configuration.isPressed ? 0.22 : 0.14)))
    }
}

/// Rounded text field on screen-2.
struct RoundedFieldStyle: TextFieldStyle {
    func _body(configuration: TextField<Self._Label>) -> some View {
        configuration
            .padding(.horizontal, 16).frame(minHeight: 52)
            .background(RoundedRectangle(cornerRadius: 15).fill(OrbitStyle.screen2))
    }
}

/// Sheet grabber: 44 × 5, fully rounded, line-2.
struct Grabber: View {
    var body: some View {
        Capsule().fill(OrbitStyle.line2).frame(width: 44, height: 5).frame(maxWidth: .infinity)
    }
}

/// Sheet title (21 bold) with an optional accent-ink accessory on the right.
struct SheetTitle: View {
    let title: String
    var accessory: String? = nil
    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(title).font(.orbitSheetTitle).tracking(-0.42).foregroundStyle(OrbitStyle.ink).lineLimit(1)
            Spacer(minLength: 8)
            if let accessory { Text(accessory).font(.orbitAccessory).foregroundStyle(OrbitStyle.accentInk) }
        }
    }
}

/// 1 pt hairline in the line colour.
struct Hairline: View {
    var body: some View { Rectangle().fill(OrbitStyle.line).frame(height: 1) }
}

/// Circle with white bold initials at 36 % of the diameter.
struct InitialsAvatar: View {
    let initials: String
    let color: Color
    var size: CGFloat = 42
    var body: some View {
        Text(initials).font(.system(size: size * 0.36, weight: .bold)).foregroundStyle(.white)
            .frame(width: size, height: size).background(Circle().fill(color))
    }
}

/// Battery: 25 × 13 outline (1.5 pt ink-3, radius 3), accent fill (red at 20 % or less), then the %.
struct BatteryView: View {
    let pct: Int
    var body: some View {
        let low = pct <= 20
        HStack(spacing: 5) {
            HStack(spacing: 0.5) {
                ZStack(alignment: .leading) {
                    RoundedRectangle(cornerRadius: 3).stroke(OrbitStyle.ink3, lineWidth: 1.5)
                    RoundedRectangle(cornerRadius: 1.5).fill(low ? OrbitStyle.sos : OrbitStyle.accent)
                        .frame(width: max(1.5, 20 * CGFloat(min(max(pct, 0), 100)) / 100), height: 8)
                        .padding(.leading, 2.5)
                }
                .frame(width: 25, height: 13)
                RoundedRectangle(cornerRadius: 1).fill(OrbitStyle.ink3).frame(width: 1.5, height: 5)
            }
            Text("\(pct)%").font(.system(size: 13, weight: .semibold)).foregroundStyle(low ? OrbitStyle.sos : OrbitStyle.ink2)
        }
        .accessibilityElement(children: .combine)
    }
}

/// Place icon tile: 39 square, radius 12, accent-soft, accent-ink pin.
struct PlaceTile: View {
    var body: some View {
        Image(systemName: "mappin.and.ellipse").font(.system(size: 17, weight: .semibold)).foregroundStyle(OrbitStyle.accentInk)
            .frame(width: 39, height: 39).background(RoundedRectangle(cornerRadius: 12).fill(OrbitStyle.accentSoft))
    }
}

/// See-through capsule over the map: glass + blur, hairline border, soft shadow.
struct GlassCapsule: ViewModifier {
    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 13).padding(.vertical, 8)
            .background(Capsule().fill(.ultraThinMaterial))
            .background(Capsule().fill(OrbitStyle.glass))
            .overlay(Capsule().stroke(OrbitStyle.line, lineWidth: 1))
            .shadow(color: .black.opacity(0.18), radius: 16, y: 12)
    }
}

extension View {
    func glassCapsule() -> some View { modifier(GlassCapsule()) }
}

/// Light, dark or follow the phone (Settings → Appearance), stored as "appearance".
enum Appearance {
    static func scheme(_ v: String) -> ColorScheme? { v == "light" ? .light : v == "dark" ? .dark : nil }
}

/// Segmented control (spec: Pause): capsule track on screen-2, selected segment on screen with a soft shadow.
struct Segmented: View {
    let options: [(String, String)]
    @Binding var selection: String
    var track: Color = OrbitStyle.screen2
    var thumb: Color = OrbitStyle.screen
    var body: some View {
        HStack(spacing: 0) {
            ForEach(options, id: \.0) { opt in
                let on = opt.0 == selection
                Button { selection = opt.0 } label: {
                    Text(opt.1).font(.system(size: 14, weight: on ? .bold : .medium))
                        .foregroundStyle(on ? OrbitStyle.ink : OrbitStyle.ink2)
                        .frame(maxWidth: .infinity, minHeight: 36)
                        .background(Capsule().fill(on ? thumb : .clear)
                            .shadow(color: .black.opacity(on ? 0.10 : 0), radius: 4, y: 2))
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
        .padding(4)
        .background(Capsule().fill(track))
    }
}

/// The Orbit logo (design/logo/orbit-logo.svg), drawn as the website does: a rounded
/// gradient square, a ring, a centre dot and an orbit dot that can circle slowly.
struct OrbitLogo: View {
    var size: CGFloat = 62
    var spin = false
    var body: some View {
        let u = size / 28
        TimelineView(.animation(paused: !spin)) { ctx in
            let angle: Double = spin ? ctx.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 12) / 12 * 2 * Double.pi : 0
            ZStack {
                RoundedRectangle(cornerRadius: 9 * u)
                    .fill(LinearGradient(stops: [.init(color: Color(red: 0.31, green: 0.82, blue: 0.74), location: 0),
                                                 .init(color: Color(red: 0.06, green: 0.62, blue: 0.54), location: 0.55),
                                                 .init(color: Color(red: 0.04, green: 0.43, blue: 0.38), location: 1)],
                                         startPoint: .topLeading, endPoint: .bottomTrailing))
                Circle().stroke(.white.opacity(0.75), lineWidth: 1.5 * u).frame(width: 16.5 * u, height: 16.5 * u)
                Circle().fill(.white).frame(width: 6 * u, height: 6 * u)
                Circle().fill(.white).frame(width: 5 * u, height: 5 * u)
                    .offset(x: 9 * u * CGFloat(sin(angle)), y: -9 * u * CGFloat(cos(angle)))
            }
            .frame(width: size, height: size)
        }
        .accessibilityLabel("Orbit")
    }
}
