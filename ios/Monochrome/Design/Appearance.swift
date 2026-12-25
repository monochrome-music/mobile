import SwiftUI
import MonochromeCore

struct MonoColors: Sendable {
    let black: Color
    let surface: Color
    let raised: Color
    let elevated: Color
    let line: Color
    let text: Color
    let muted: Color
    let faint: Color
    let accent: Color
    let onText: Color
    let error: Color
    let light: Bool

    init(_ p: ThemePalette) {
        black = Color(hex: p.background)
        surface = Color(hex: p.surface)
        raised = Color(hex: p.raised)
        elevated = Color(hex: p.elevated)
        line = Color(hex: p.line)
        text = Color(hex: p.text)
        muted = Color(hex: p.muted)
        faint = Color(hex: p.faint)
        accent = Color(hex: p.accent)
        onText = Color(hex: p.onText)
        error = Color(hex: p.error)
        light = p.light
    }
}

struct ThemeChoice: Identifiable, Sendable {
    let id: String
    let name: String
    let light: Bool
    let swatch: [Color]

    init(_ o: ThemeOption) {
        id = o.id
        name = o.name
        light = o.light
        swatch = o.swatch.map { Color(hex: $0) }
    }
}

struct AccentChoice: Identifiable, Sendable {
    let id: String
    let name: String
    let color: Color

    init(_ o: AccentOption) {
        id = o.id
        name = o.name
        color = Color(hex: o.color)
    }
}

@Observable
final class Appearance: @unchecked Sendable {
    static let shared = Appearance()
    static let fontScales: ClosedRange<Double> = 0.85...1.3

    @ObservationIgnored private let defaults = UserDefaults.standard
    @ObservationIgnored let themes = themeOptions().map(ThemeChoice.init)
    @ObservationIgnored let accents = accentOptions().map(AccentChoice.init)

    var theme: String {
        didSet { defaults.set(theme, forKey: "appearance.theme"); resolve() }
    }
    var accent: String {
        didSet { defaults.set(accent, forKey: "appearance.accent"); resolve() }
    }
    var dynamicColors: Bool {
        didSet { defaults.set(dynamicColors, forKey: "appearance.dynamicColors") }
    }
    var fontScale: Double {
        didSet { defaults.set(fontScale, forKey: "appearance.fontScale") }
    }
    var squareCover: Bool {
        didSet { defaults.set(squareCover, forKey: "appearance.squareCover") }
    }
    var liquidGlass: Bool {
        didSet { defaults.set(liquidGlass, forKey: "appearance.liquidGlass") }
    }
    var systemDark = true {
        didSet { if oldValue != systemDark, theme == "system" { resolve() } }
    }
    private(set) var colors: MonoColors

    private init() {
        let d = UserDefaults.standard
        let t = d.string(forKey: "appearance.theme") ?? "monochrome"
        theme = t
        let ac = d.string(forKey: "appearance.accent") ?? ""
        accent = ac
        dynamicColors = d.object(forKey: "appearance.dynamicColors") as? Bool ?? true
        let scale = d.double(forKey: "appearance.fontScale")
        fontScale = scale == 0 ? 1 : min(max(scale, Self.fontScales.lowerBound), Self.fontScales.upperBound)
        squareCover = d.bool(forKey: "appearance.squareCover")
        liquidGlass = d.object(forKey: "appearance.liquidGlass") as? Bool ?? true
        let dark = UITraitCollection.current.userInterfaceStyle != .light
        systemDark = dark
        colors = MonoColors(Self.palette(id: t, systemDark: dark, accent: ac))
    }

    var themeAccent: Color {
        Color(hex: themePalette(id: theme, systemDark: systemDark, accent: "").accent)
    }

    func pickAccent(_ value: String) {
        accent = value
        if !value.isEmpty { dynamicColors = false }
    }

    var scheme: ColorScheme? {
        theme == "system" ? nil : colors.light ? .light : .dark
    }

    private func resolve() {
        colors = MonoColors(Self.palette(id: theme, systemDark: systemDark, accent: accent))
    }
}

private struct AppearanceModifier: ViewModifier {
    @Environment(\.colorScheme) private var system

    func body(content: Content) -> some View {
        let a = Appearance.shared
        content
            .preferredColorScheme(a.scheme)
            .tint(Mono.text)
            .onAppear { a.systemDark = system != .light }
            .onChange(of: system) { _, s in a.systemDark = s != .light }
    }
}

extension View {
    func monoAppearance() -> some View {
        modifier(AppearanceModifier())
    }
}

extension Color {
    var contrasting: Color {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor(self).getRed(&r, green: &g, blue: &b, alpha: &a)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b > 0.5 ? .black : .white
    }
}
