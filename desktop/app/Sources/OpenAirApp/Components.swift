import AppKit
import OpenAirClient
import OpenAirCore
import SwiftUI

typealias P = Theme.Palette
typealias T = Theme.Typography

/// The OpenAir icon: Timidlly's green tile with the open ring and the leaf
/// (design/mark.py, small-size drawing).
struct BrandMark: View {
    var size: CGFloat = 16
    var body: some View {
        RoundedRectangle(cornerRadius: size * 0.3135, style: .circular).fill(Color(nsColor: NSColor(hex: 0x019961)))
            .overlay(BrandSymbol().fill(.white))
            .frame(width: size, height: size)
            .accessibilityHidden(true)
    }
}

/// The open ring and the leaf, on a 512 unit box.
struct BrandSymbol: Shape {
    func path(in rect: CGRect) -> Path {
        let k = rect.width / 512
        func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: rect.minX + x * k, y: rect.minY + y * k) }
        var path = Path()
        let c = p(228, 284)
        // Ring opened toward the top right. Angles are in y-down coordinates:
        // clockwise: true walks from the upper cut over the left to the lower cut.
        path.addArc(center: c, radius: 138 * k, startAngle: .degrees(-69.85), endAngle: .degrees(-20.15), clockwise: true)
        path.addArc(center: c, radius: 78 * k, startAngle: .degrees(3.04), endAngle: .degrees(-93.04), clockwise: false)
        path.closeSubpath()
        // The leaf, rising to the top right.
        path.move(to: p(269, 243))
        path.addCurve(to: p(407, 105), control1: p(269, 166.8), control2: p(330.8, 105))
        path.addCurve(to: p(269, 243), control1: p(407, 181.2), control2: p(345.2, 243))
        path.closeSubpath()
        return path
    }
}

/// "by Timidlly", for the first run and About.
struct ByTimidlly: View {
    var body: some View {
        HStack(spacing: 4) {
            Text("by").font(T.callout).foregroundStyle(P.ink2)
            if let url = Bundle.main.url(forResource: "timidlly-mark", withExtension: "png"), let mark = NSImage(contentsOf: url) {
                Image(nsImage: mark).resizable().frame(width: 15, height: 15)
            }
            Text("Timidlly").font(T.brand(13)).foregroundStyle(P.ink)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("by Timidlly")
    }
}

struct Keycap: View {
    let text: String
    var lit = false
    var body: some View {
        Text(text)
            .font(T.mono)
            .foregroundStyle(P.ink2)
            .padding(.horizontal, 6)
            .frame(height: 20)
            .background(RoundedRectangle(cornerRadius: 5).fill(P.surface))
            .overlay(RoundedRectangle(cornerRadius: 5).stroke(lit ? P.brand : P.hairlineStrong, lineWidth: lit ? 1.5 : 0.5))
    }
}

/// Dry-run | Background | Drive | Guide, styled like the mock (selected capsule on a sunken track).
struct ModeSegments: View {
    @Binding var mode: InputMode
    var driveAllowed: Bool
    var body: some View {
        HStack(spacing: 2) {
            ForEach(InputMode.allCases, id: \.self) { m in
                let disabled = m == .drive && !driveAllowed
                Button { if !disabled { mode = m } } label: {
                    Text(m.title)
                        .font(.system(size: 12, weight: mode == m ? .semibold : .regular))
                        .foregroundStyle(disabled ? P.ink3 : P.ink)
                        .frame(maxWidth: .infinity)
                        .frame(height: 26)
                        .background {
                            if mode == m {
                                Capsule().fill(P.surface)
                                    .shadow(color: .black.opacity(0.08), radius: 1.5, y: 1)
                            }
                        }
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .help(disabled ? "Turn on Allow Drive mode in Settings first" : m.note)
                .accessibilityLabel(m.title)
                .accessibilityAddTraits(mode == m ? .isSelected : [])
            }
        }
        .padding(2)
        .background(Capsule().fill(P.surfaceSunken))
        .animation(Theme.Motion.snappy, value: mode)
    }
}

extension InputMode {
    var title: String {
        switch self {
        case .dryRun: return "Dry-run"
        case .background: return "Background"
        case .drive: return "Drive"
        case .guide: return "Guide"
        }
    }
    var note: String {
        switch self {
        case .dryRun: return "Shows what it would do. Nothing is clicked."
        case .background: return "Acts in your apps while you keep working. Your pointer stays put."
        case .drive: return "Uses your real mouse and keyboard. Move to take over."
        case .guide: return "Explains, points and draws. You do the clicking; it never acts."
        }
    }
}

/// 16 pt status glyph for a step or task.
struct StepGlyph: View {
    let status: Step.Status
    var time: Double = 0
    var body: some View {
        ZStack {
            switch status {
            case .done:
                Circle().fill(P.brandSoft)
                Image(systemName: "checkmark").font(.system(size: 7.5, weight: .bold)).foregroundStyle(P.brandText)
            case .active:
                Circle().fill(P.brandSoft)
                Circle().fill(P.brand).frame(width: 6, height: 6)
                    .opacity(Theme.Motion.reduce ? 1 : 0.5 + 0.5 * cos(time * 4))
            case .waiting:
                Circle().stroke(P.hold, lineWidth: 2).padding(2)
            case .todo:
                Circle().stroke(P.ink3, lineWidth: 1).padding(1.5)
            case .failed:
                Circle().fill(P.danger.opacity(0.14))
                Image(systemName: "xmark").font(.system(size: 7, weight: .bold)).foregroundStyle(P.danger)
            }
        }
        .frame(width: 16, height: 16)
        .accessibilityHidden(true)
    }
}

struct SectionHeader: View {
    let text: String
    var trailing: AnyView? = nil
    var body: some View {
        HStack {
            Text(text).font(T.caption).foregroundStyle(P.ink3)
            Spacer()
            trailing
        }
    }
}

struct PrimaryButton: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12.5, weight: .semibold))
            .foregroundStyle(P.actionText)
            .padding(.horizontal, 14)
            .frame(height: 30)
            .background(Capsule().fill(P.action))
            .opacity(configuration.isPressed ? 0.8 : 1)
    }
}

struct SecondaryButton: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12.5, weight: .medium))
            .foregroundStyle(P.ink)
            .padding(.horizontal, 12)
            .frame(height: 30)
            .background(Capsule().fill(P.surface))
            .overlay(Capsule().stroke(P.hairlineStrong, lineWidth: 1))
            .opacity(configuration.isPressed ? 0.7 : 1)
    }
}

struct LinkButton: ButtonStyle {
    var color: Color = P.ink2
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(T.callout).foregroundStyle(color).opacity(configuration.isPressed ? 0.6 : 1)
    }
}

/// Switch tinted Brand in every window state (the system switch greys out
/// in inactive windows, which reads as "off").
struct BrandSwitch: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack {
            configuration.label
            Spacer()
            Button { configuration.isOn.toggle() } label: {
                ZStack(alignment: configuration.isOn ? .trailing : .leading) {
                    Capsule().fill(configuration.isOn ? P.brand : P.ink.opacity(0.12)).frame(width: 32, height: 19)
                    Circle().fill(.white).shadow(color: .black.opacity(0.2), radius: 1, y: 0.5).frame(width: 17, height: 17).padding(1)
                }
                .animation(Theme.Motion.snappy, value: configuration.isOn)
            }
            .buttonStyle(.plain)
        }
        .accessibilityRepresentation {
            Toggle(isOn: configuration.$isOn) { configuration.label }
                .toggleStyle(.switch)
        }
    }
}

struct FormHeader: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View { Text(text).font(T.caption).foregroundStyle(P.ink3) }
}

func formatDuration(_ s: Double) -> String {
    if s < 10 { return String(format: "%.1f s", s) }
    if s < 60 { return String(format: "%.0f s", s) }
    if s < 3600 { return String(format: "%.0f min", s / 60) }
    return String(format: "%.0f h", s / 3600)
}
