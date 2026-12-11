import SwiftUI
import UIKit

/// Calm, minimal palette: one teal accent, soft neutral surfaces, red only for SOS.
enum OrbitStyle {
    static let accent = Color(red: 0.06, green: 0.62, blue: 0.54)
    static let sos = Color(red: 0.90, green: 0.28, blue: 0.30)
    static let paused = Color(red: 0.54, green: 0.56, blue: 0.60)
    static let card = Color(uiColor: .secondarySystemBackground)
    static let avatarColors: [UIColor] = [
        UIColor(red: 0.06, green: 0.62, blue: 0.54, alpha: 1), UIColor(red: 0.36, green: 0.42, blue: 1.0, alpha: 1),
        UIColor(red: 0.96, green: 0.62, blue: 0.04, alpha: 1), UIColor(red: 0.93, green: 0.28, blue: 0.60, alpha: 1),
        UIColor(red: 0.55, green: 0.36, blue: 0.96, alpha: 1), UIColor(red: 0.06, green: 0.73, blue: 0.51, alpha: 1),
        UIColor(red: 0.23, green: 0.51, blue: 0.96, alpha: 1), UIColor(red: 0.94, green: 0.42, blue: 0.30, alpha: 1),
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

    /// Round map pin with initials, white ring and soft shadow.
    static func pin(id: String, name: String, sos: Bool, paused: Bool) -> UIImage {
        let size = CGSize(width: 48, height: 48)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let c = ctx.cgContext
            c.setShadow(offset: CGSize(width: 0, height: 1.5), blur: 4, color: UIColor.black.withAlphaComponent(0.25).cgColor)
            UIColor.white.setFill()
            c.fillEllipse(in: CGRect(x: 4, y: 4, width: 40, height: 40))
            c.setShadow(offset: .zero, blur: 0)
            (sos ? UIColor(OrbitStyle.sos) : paused ? UIColor(OrbitStyle.paused) : uiColor(for: id)).setFill()
            c.fillEllipse(in: CGRect(x: 7, y: 7, width: 34, height: 34))
            let text = initials(name) as NSString
            let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 15, weight: .bold), .foregroundColor: UIColor.white]
            let ts = text.size(withAttributes: attrs)
            text.draw(at: CGPoint(x: (size.width - ts.width) / 2, y: (size.height - ts.height) / 2), withAttributes: attrs)
        }
    }
}

/// Full-width rounded pill button.
struct PillButtonStyle: ButtonStyle {
    var color: Color = OrbitStyle.accent
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.semibold))
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity, minHeight: 52)
            .background(Capsule().fill(color.opacity(configuration.isPressed ? 0.8 : 1)))
    }
}

/// Rounded text field matching the Android look.
struct RoundedFieldStyle: TextFieldStyle {
    func _body(configuration: TextField<Self._Label>) -> some View {
        configuration
            .padding(.horizontal, 16).frame(minHeight: 52)
            .background(RoundedRectangle(cornerRadius: 18).fill(Color(uiColor: .secondarySystemBackground)))
    }
}
