import CoreText
import Foundation
import MonochromeCore
import SwiftUI

@Observable
final class CustomThemeStore: @unchecked Sendable {
    static let shared = CustomThemeStore()
    static let maxSaved = 50
    static let fontWeights: [UInt32] = [400, 500, 700]

    @ObservationIgnored private let defaults = UserDefaults.standard
    @ObservationIgnored let presets: [ThemeSpec] = themePresets()
    @ObservationIgnored var loader: ThemeFontsLoader? {
        didSet { loadFonts() }
    }
    @ObservationIgnored private var requested: Set<String> = []

    private(set) var active: ThemeSpec
    private(set) var saved: [ThemeSpec]
    private(set) var fontNames: [String: String] = [:]

    private init() {
        let d = UserDefaults.standard
        active = d.string(forKey: "appearance.customTheme").flatMap { themeDecode(input: $0) } ?? themeDefault()
        saved = (d.stringArray(forKey: "appearance.myThemes") ?? []).compactMap { themeDecode(input: $0) }
    }

    var isActive: Bool { Appearance.shared.theme == "custom" }

    var palette: ThemePalette {
        var p = themeSpecPalette(spec: active)
        if !active.effects.borders { p.line = p.background }
        return p
    }

    func apply(_ spec: ThemeSpec) {
        active = themeValidate(spec: spec)
        defaults.set(themeEncode(spec: active), forKey: "appearance.customTheme")
        Appearance.shared.theme = "custom"
        loadFonts()
    }

    func edit(_ change: (inout ThemeSpec) -> Void) {
        var next = active
        change(&next)
        apply(next)
    }

    func reset() {
        apply(themeDefault())
    }

    func save(_ spec: ThemeSpec) {
        let clean = themeValidate(spec: spec)
        var list = saved.filter { $0.name.caseInsensitiveCompare(clean.name) != .orderedSame }
        list.insert(clean, at: 0)
        saved = Array(list.prefix(Self.maxSaved))
        persistSaved()
    }

    func delete(_ spec: ThemeSpec) {
        saved.removeAll { $0 == spec }
        persistSaved()
    }

    private func persistSaved() {
        defaults.set(saved.map { themeEncode(spec: $0) }, forKey: "appearance.myThemes")
    }

    func fontName(_ family: String, weight: UInt32) -> String? {
        if let exact = fontNames[Self.key(family, weight)] { return exact }
        for w in Self.fontWeights { if let any = fontNames[Self.key(family, w)] { return any } }
        return nil
    }

    private static func key(_ family: String, _ weight: UInt32) -> String { "\(family)|\(weight)" }

    func loadFonts() {
        guard isActive, let loader else { return }
        let families = Set([active.fonts.body, active.fonts.display].filter { !$0.isEmpty })
        for family in families {
            for weight in Self.fontWeights {
                let key = Self.key(family, weight)
                guard !requested.contains(key) else { continue }
                requested.insert(key)
                Task.detached(priority: .utility) {
                    guard let path = await loader.fontFile(family: family, weight: weight),
                          let name = Self.register(path) else { return }
                    await MainActor.run { CustomThemeStore.shared.fontNames[key] = name }
                }
            }
        }
    }

    private static func register(_ path: String) -> String? {
        let url = URL(fileURLWithPath: path) as CFURL
        var error: Unmanaged<CFError>?
        _ = CTFontManagerRegisterFontsForURL(url, .process, &error)
        guard let descriptors = CTFontManagerCreateFontDescriptorsFromURL(url) as? [CTFontDescriptor],
              let first = descriptors.first,
              let name = CTFontDescriptorCopyAttribute(first, kCTFontNameAttribute) as? String
        else { return nil }
        return name
    }
}

enum CoverShape: String {
    case rounded, square, circle
}

enum PlayerStyle: String {
    case floating, docked, minimal
}

enum ThemeLook {
    private static var spec: ThemeSpec? {
        let store = CustomThemeStore.shared
        return store.isActive ? store.active : nil
    }

    static var custom: Bool { spec != nil }
    static var textScale: Double { Appearance.shared.fontScale * (spec?.scale.text ?? 1) }
    static var weightScale: Double { spec?.scale.weight ?? 1 }
    static var radiusScale: CGFloat { CGFloat(spec?.scale.radius ?? 1) }
    static var density: CGFloat { CGFloat(spec?.scale.density ?? 1) }
    static var shadows: Bool { spec?.effects.shadows ?? true }
    static var themeGlass: Bool { spec?.effects.glass ?? true }
    static var glass: Bool { Appearance.shared.liquidGlass && themeGlass }
    static var glow: Double { spec?.effects.glow ?? 0 }

    static var covers: CoverShape {
        guard let spec else { return .rounded }
        return CoverShape(rawValue: spec.layout.covers) ?? .rounded
    }

    static var player: PlayerStyle {
        guard let spec else { return .floating }
        return PlayerStyle(rawValue: spec.layout.player) ?? .floating
    }

    static var cardScale: CGFloat {
        switch spec?.layout.cards {
        case "small": 0.82
        case "large": 1.2
        default: 1
        }
    }

    static var headingCase: Text.Case? {
        switch spec?.layout.headings {
        case "upper": .uppercase
        case "lower": .lowercase
        default: nil
        }
    }

    static func radius(_ r: CGFloat) -> CGFloat { r * radiusScale }
    static func space(_ v: CGFloat) -> CGFloat { (v * density).rounded() }

    static func coverShape(circle: Bool, radius: CGFloat) -> AnyShape {
        if circle { return AnyShape(Circle()) }
        switch covers {
        case .circle: return AnyShape(Circle())
        case .square: return AnyShape(Rectangle())
        case .rounded: return AnyShape(RoundedRectangle(cornerRadius: Self.radius(radius), style: .continuous))
        }
    }

    static func font(size: CGFloat, weight: Font.Weight, display: Bool) -> Font {
        let scaled = size * textScale
        let w = scaledWeight(weight)
        guard let spec else { return .system(size: scaled, weight: weight) }
        let family = display && !spec.fonts.display.isEmpty ? spec.fonts.display : spec.fonts.body
        let target: UInt32 = w.value >= 650 ? 700 : w.value >= 480 ? 500 : 400
        if let name = CustomThemeStore.shared.fontName(family, weight: target) {
            return .custom(name, fixedSize: scaled)
        }
        return .system(size: scaled, weight: w.weight)
    }

    private static let weights: [(Font.Weight, Double)] = [
        (.ultraLight, 100), (.thin, 200), (.light, 300), (.regular, 400), (.medium, 500),
        (.semibold, 600), (.bold, 700), (.heavy, 800), (.black, 900),
    ]

    private static func scaledWeight(_ weight: Font.Weight) -> (weight: Font.Weight, value: Double) {
        let base = weights.first { $0.0 == weight }?.1 ?? 400
        let value = min(max(base * weightScale, 100), 900)
        let nearest = weights.min { abs($0.1 - value) < abs($1.1 - value) }?.0 ?? weight
        return (nearest, value)
    }
}

extension MonoTextStyle {
    var display: Bool { size >= 20 }
    var themedFont: Font { ThemeLook.font(size: size, weight: weight, display: display) }
    var textCase: Text.Case? { display ? ThemeLook.headingCase : nil }
}

extension Appearance {
    static func palette(id: String, systemDark: Bool, accent: String) -> ThemePalette {
        id == "custom" ? CustomThemeStore.shared.palette : themePalette(id: id, systemDark: systemDark, accent: accent)
    }

    var artColors: Bool { dynamicColors && theme != "custom" }
    var squareCovers: Bool { ThemeLook.custom ? ThemeLook.covers == .square : squareCover }
}

extension View {
    func themedShadow(color: Color, radius: CGFloat, x: CGFloat = 0, y: CGFloat = 0) -> some View {
        shadow(color: ThemeLook.shadows ? color : .clear, radius: ThemeLook.shadows ? radius : 0, x: x, y: y)
    }

    func themeGlow(_ color: Color? = nil, radius: CGFloat = 18) -> some View {
        let g = ThemeLook.glow
        return shadow(color: (color ?? Mono.defaultAccent).opacity(g * 0.75), radius: radius * g)
    }

    func headingCase(_ style: MonoTextStyle) -> some View {
        transformEnvironment(\.textCase) { if let c = style.textCase { $0 = c } }
    }
}

extension ThemeSpec: @retroactive Identifiable {
    public var id: String { themeEncode(spec: self) }
}

extension ThemeSpec {
    var swatch: [Color] {
        [colors.background, colors.surface2, colors.text, colors.accent].map { Color(hexString: $0) }
    }
}

extension Color {
    init(hexString: String) {
        let body = hexString.hasPrefix("#") ? String(hexString.dropFirst()) : hexString
        self.init(hex: UInt32(body, radix: 16) ?? 0)
    }
}
