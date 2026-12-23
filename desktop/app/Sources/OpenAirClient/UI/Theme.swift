import AppKit
import SwiftUI

/// OpenAir design tokens (design/tokens.json). Every colour, font,
/// radius, spring and timing used by the overlay and the app comes from here.
public enum Theme {
    /// Light/dark colour from two hex values (alpha optional).
    static func dynamic(_ light: UInt32, _ dark: UInt32, la: CGFloat = 1, da: CGFloat = 1) -> Color {
        Color(nsColor: NSColor(name: nil) { app in
            let isDark = app.bestMatch(from: [.darkAqua, .vibrantDark, .accessibilityHighContrastDarkAqua]) != nil
            return isDark ? NSColor(hex: dark, alpha: da) : NSColor(hex: light, alpha: la)
        })
    }

    public enum Palette {
        // Values: design/tokens.json. One color: Timidlly green, plus neutrals.
        // hold and danger are green and ink on purpose: states are told by
        // icon and words, never by another color.
        public static let brand = dynamic(0x019961, 0x14B87A)
        public static let brandHi = dynamic(0x1DB57C, 0x3FD29A)
        public static let brandDeep = dynamic(0x017A4E, 0x0E9A65)
        public static let brandSoft = dynamic(0x019961, 0x14B87A, la: 0.14, da: 0.22)
        /// Brand colour for words: passes AA on every surface.
        public static let brandText = dynamic(0x017A4E, 0x5FDDAA)
        /// Main buttons. White on it (light) and ink on it (dark) pass AA.
        public static let action = dynamic(0x017A4E, 0x5FDDAA)
        public static let actionText = dynamic(0xFFFFFF, 0x06231B)
        public static let sky = dynamic(0x019961, 0x14B87A)
        public static let hold = dynamic(0x017A4E, 0x5FDDAA)
        public static let holdDeep = dynamic(0x01633F, 0x3FD29A)
        public static let danger = dynamic(0x0A2922, 0xF1F6F4)
        /// Ink behind the white "!" in both modes.
        public static let errorFill = dynamic(0x0A2922, 0x0A2922)
        public static let landed = dynamic(0x019961, 0x14B87A)
        public static let ink = dynamic(0x0A2922, 0xF1F6F4)
        public static let ink2 = dynamic(0x47605A, 0xAEC2BB)
        public static let ink3 = dynamic(0x667C75, 0x86A097)
        public static let hairline = dynamic(0x0A2922, 0xFFFFFF, la: 0.12, da: 0.10)
        public static let hairlineStrong = dynamic(0x0A2922, 0xFFFFFF, la: 0.22, da: 0.18)
        public static let surface = dynamic(0xFFFFFF, 0x0E2620)
        public static let surfaceSunken = dynamic(0xEDF1EF, 0x0A1E19)
        public static let materialTint = dynamic(0xFFFFFF, 0x0E2620, la: 0.72, da: 0.78)
        public static let stratos = Color(nsColor: NSColor(hex: 0x071814))
    }

    public enum Gradient {
        public static func colors(for s: BuddyState) -> [Color] {
            switch s {
            case .waiting, .paused: return [Palette.brand, Palette.brandDeep, Palette.brandDeep]
            case .error: return [Palette.errorFill.opacity(0.85), Palette.errorFill, Palette.errorFill]
            default: return [Palette.brandHi, Palette.brand, Palette.brandDeep]
            }
        }
        public static func body(for s: BuddyState) -> LinearGradient {
            LinearGradient(colors: colors(for: s), startPoint: .topLeading, endPoint: .bottomTrailing)
        }
        /// Air: pale green down to a deeper tint of it, for onboarding art.
        public static let air = LinearGradient(
            colors: [Color(nsColor: NSColor(hex: 0xF4F6F5)), Color(nsColor: NSColor(hex: 0xE9F3EE)), Color(nsColor: NSColor(hex: 0xDDF1E8)), Color(nsColor: NSColor(hex: 0xC8E8D9))],
            startPoint: .top, endPoint: .bottom)
    }

    public enum Typography {
        /// Space Grotesk, as on Timidlly's site; the system font when it is not
        /// in the bundle (swift run, tests).
        public static func brand(_ size: CGFloat) -> Font {
            NSFont(name: "SpaceGrotesk-SemiBold", size: size) == nil
                ? Font.system(size: size, weight: .semibold) : Font.custom("SpaceGrotesk-SemiBold", fixedSize: size)
        }
        public static var display: Font { brand(26) }
        public static var title: Font { brand(16) }
        public static let headline = Font.system(size: 13, weight: .semibold)
        public static let body = Font.system(size: 13)
        public static let bubble = Font.system(size: 13.5, weight: .medium)
        public static let label = Font.system(size: 12, weight: .semibold)
        public static let callout = Font.system(size: 12)
        public static let caption = Font.system(size: 11, weight: .medium)
        public static let mono = Font.system(size: 11, design: .monospaced)
        public static let monoStrong = Font.system(size: 11, weight: .semibold, design: .monospaced)
    }

    public enum Radius {
        public static let bubble: CGFloat = 14, popover: CGFloat = 18, window: CGFloat = 14, card: CGFloat = 14
        public static let field: CGFloat = 22, button: CGFloat = 15, segment: CGFloat = 13, keycap: CGFloat = 7
    }

    public enum Space {
        public static let s4: CGFloat = 4, s6: CGFloat = 6, s8: CGFloat = 8, s12: CGFloat = 12
        public static let s16: CGFloat = 16, s20: CGFloat = 20, s24: CGFloat = 24, s32: CGFloat = 32
        public static let popoverPadding: CGFloat = 14
    }

    public enum Motion {
        public static var reduce: Bool { NSWorkspace.shared.accessibilityDisplayShouldReduceMotion }
        static func spring(_ r: Double, _ d: Double) -> Animation {
            reduce ? .easeOut(duration: 0.2) : .spring(response: r, dampingFraction: d)
        }
        public static var snappy: Animation { spring(0.28, 0.82) }
        public static var buddy: Animation { spring(0.42, 0.72) }
        public static var soft: Animation { spring(0.55, 0.90) }
        public static var pop: Animation { spring(0.32, 0.60) }
    }

    public enum Duration {
        public static let micro = 0.12, fast = 0.18, base = 0.24, slow = 0.40
    }

    public enum Buddy {
        public static let size: CGFloat = 28
        public static let tip = CGPoint(x: 3, y: 3)
        public static let tipToCenter = CGSize(width: 13, height: 13)
        public static let restOffset = CGSize(width: 24, height: 20)
        public static let breathPeriod: Double = 3.6
        public static func flightDuration(_ d: CGFloat) -> Double { min(max(Double(d) / 900, 0.55), 1.2) / speed.factor }

        /// How fast the companion glides to a target (Settings > Drawings).
        public enum Speed: String, CaseIterable, Sendable {
            case slow, normal, fast
            public var factor: Double { self == .slow ? 0.65 : self == .fast ? 1.6 : 1 }
        }
        nonisolated(unsafe) public static var speed: Speed = .normal
        public static func arcLift(_ d: CGFloat) -> CGFloat { min(d * 0.22, 110) }
        public static let trailSamples = 12
        public static let trailStep: Double = 0.022
        public static let maxTilt: Double = 40
        public static let pillGap: CGFloat = 22
    }

    public enum Accessibility {
        public static var increaseContrast: Bool { NSWorkspace.shared.accessibilityDisplayShouldIncreaseContrast }
        public static var reduceTransparency: Bool { NSWorkspace.shared.accessibilityDisplayShouldReduceTransparency }
    }
}

/// What the Leaf shows. One mapping from protocol labels, in one place.
public enum BuddyState: String, CaseIterable, Sendable {
    case idle, listening, thinking, working, waiting, paused, error, done

    public init(label: String) {
        switch label {
        case "Listening": self = .listening
        case "Thinking": self = .thinking
        case "Working": self = .working
        case "Paused": self = .paused
        case "Waiting for you": self = .waiting
        default: self = .idle
        }
    }

    public var word: String {
        switch self {
        case .idle: return ""
        case .listening: return "Listening"
        case .thinking: return "Thinking"
        case .working: return "Working"
        case .waiting: return "Waiting for you"
        case .paused: return "Paused"
        case .error: return "Error"
        case .done: return "Done"
        }
    }

    public var dot: Color {
        switch self {
        case .waiting, .paused: return Theme.Palette.hold
        case .error: return Theme.Palette.danger
        case .done: return Theme.Palette.landed
        default: return Theme.Palette.brand
        }
    }
}

extension NSColor {
    convenience init(hex: UInt32, alpha: CGFloat = 1) {
        self.init(srgbRed: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255,
                  blue: CGFloat(hex & 0xFF) / 255, alpha: alpha)
    }
}

/// Material that honours Reduce Transparency and Increase Contrast.
public struct FloatingSurface<S: Shape>: ViewModifier {
    let shape: S
    let material: Material
    public func body(content: Content) -> some View {
        let solid = Theme.Accessibility.reduceTransparency || Theme.Accessibility.increaseContrast
            || ProcessInfo.processInfo.environment["OPENAIR_SOLID"] == "1"
        content
            .background {
                if solid {
                    shape.fill(Theme.Palette.surface)
                } else {
                    shape.fill(material).overlay(shape.fill(Theme.Palette.materialTint))
                }
            }
            .overlay(shape.stroke(Theme.Accessibility.increaseContrast ? Theme.Palette.ink.opacity(0.35) : Theme.Palette.hairline,
                                  lineWidth: Theme.Accessibility.increaseContrast ? 1 : 0.5))
            .shadow(color: .black.opacity(0.16), radius: 9, y: 6)
            .shadow(color: .black.opacity(0.10), radius: 1, y: 1)
    }
}

extension View {
    public func floatingSurface<S: Shape>(_ shape: S, material: Material = .ultraThinMaterial) -> some View {
        modifier(FloatingSurface(shape: shape, material: material))
    }
}
