import SwiftUI

struct PressStyle: ButtonStyle {
    var scale: CGFloat = 0.96

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .contentShape(Rectangle())
            .scaleEffect(configuration.isPressed ? scale : 1)
            .opacity(configuration.isPressed ? 0.85 : 1)
            .animation(.spring(ratio: 0.7, stiffness: 600), value: configuration.isPressed)
    }
}

struct IconButton: View {
    let icon: String
    var size: CGFloat = 22
    var color: Color = Mono.text
    var frame: CGFloat = 44
    var glass = false
    let action: () -> Void

    var body: some View {
        if glass, ThemeLook.glass, #available(iOS 26, *) {
            Button(action: action) {
                Image(systemName: icon)
                    .font(.system(size: size * 0.9, weight: .semibold))
                    .foregroundStyle(color)
                    .frame(width: frame - 4, height: frame - 4)
                    .glassEffect(.regular, in: .circle)
                    .frame(width: frame, height: frame)
            }
            .buttonStyle(PressStyle(scale: 0.88))
        } else {
            Button(action: action) {
                Image(systemName: icon)
                    .font(.system(size: size, weight: .medium))
                    .foregroundStyle(color)
                    .frame(width: frame, height: frame)
            }
            .buttonStyle(PressStyle(scale: 0.88))
        }
    }
}

struct SectionHeader: View {
    let title: String
    var action: String?
    var onAction: (() -> Void)?

    var body: some View {
        HStack {
            Text(title).mono(.titleLarge).foregroundStyle(Mono.text)
            Spacer()
            if let action, let onAction {
                Button(action, action: onAction)
                    .mono(.labelLarge)
                    .foregroundStyle(Mono.muted)
            }
        }
        .padding(.leading, 20)
        .padding(.trailing, 12)
        .padding(.top, ThemeLook.space(28))
        .padding(.bottom, ThemeLook.space(12))
    }
}

struct ExplicitBadge: View {
    var body: some View {
        Text("E")
            .font(.system(size: 9, weight: .bold))
            .foregroundStyle(Mono.black)
            .frame(width: 15, height: 15)
            .background(Mono.muted.opacity(0.85), in: RoundedRectangle(cornerRadius: 3))
            .padding(.trailing, 6)
    }
}

struct EqualizerBars: View {
    var playing: Bool
    var color: Color
    var size: CGFloat = 16

    var body: some View {
        TimelineView(.animation(paused: !playing)) { ctx in
            let t = ctx.date.timeIntervalSinceReferenceDate
            HStack(alignment: .bottom, spacing: size * 2 / 16) {
                ForEach(0..<3, id: \.self) { i in
                    let durations = [0.42, 0.30, 0.52]
                    let phase = (t / durations[i] + Double(i) * 0.37).truncatingRemainder(dividingBy: 2)
                    let tri = phase < 1 ? phase : 2 - phase
                    let start = 0.25 + Double(i) * 0.15
                    let h = playing ? start + (1 - start) * tri : 0.3 + Double(i) * 0.1
                    RoundedRectangle(cornerRadius: 1)
                        .fill(color)
                        .frame(width: size * 4 / 16, height: size * h)
                }
            }
            .frame(width: size, height: size, alignment: .bottom)
        }
    }
}

struct LoadingState: View {
    var body: some View {
        ProgressView()
            .controlSize(.large)
            .tint(Mono.muted)
            .frame(maxWidth: .infinity, minHeight: 200)
    }
}

struct MessageState: View {
    let icon: String
    let title: String
    var message: String?
    var action: String?
    var onAction: (() -> Void)?

    var body: some View {
        VStack(spacing: 0) {
            Image(systemName: icon).font(.system(size: 40)).foregroundStyle(Mono.faint)
            Text(title).mono(.titleMedium).foregroundStyle(Mono.text).multilineTextAlignment(.center).padding(.top, 16)
            if let message {
                Text(message).mono(.bodyMedium).foregroundStyle(Mono.muted).multilineTextAlignment(.center).padding(.top, 6)
            }
            if let action, let onAction {
                PillButton(title: action, filled: true, action: onAction).padding(.top, 20)
            }
        }
        .padding(.horizontal, 40)
        .padding(.vertical, 48)
        .frame(maxWidth: .infinity)
    }
}

struct PillButton: View {
    let title: String
    var icon: String?
    var filled = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if let icon { Image(systemName: icon).font(.system(size: 15, weight: .semibold)) }
                Text(title).mono(.labelLarge)
            }
            .foregroundStyle(filled ? Mono.onText : Mono.text)
            .padding(.horizontal, 18)
            .padding(.vertical, 9)
            .glassChip(selected: filled)
        }
        .buttonStyle(PressStyle())
    }
}

struct MonoToggleStyle: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        Button { configuration.isOn.toggle() } label: {
            ZStack(alignment: configuration.isOn ? .trailing : .leading) {
                Capsule()
                    .fill(configuration.isOn ? Mono.text : Mono.text.opacity(0.08))
                    .overlay(Capsule().strokeBorder(configuration.isOn ? .clear : Mono.text.opacity(0.38), lineWidth: 1.5))
                Circle()
                    .fill(configuration.isOn ? Mono.onText : Mono.text.opacity(0.72))
                    .frame(width: configuration.isOn ? 22 : 16, height: configuration.isOn ? 22 : 16)
                    .padding(.horizontal, configuration.isOn ? 4 : 7)
            }
            .frame(width: 52, height: 30)
            .animation(.spring(ratio: 0.75, stiffness: 500), value: configuration.isOn)
        }
        .buttonStyle(.plain)
    }
}

struct Skeleton: View {
    var radius: CGFloat = 6
    @State private var on = false

    var body: some View {
        RoundedRectangle(cornerRadius: radius, style: .continuous)
            .fill(Mono.raised)
            .opacity(on ? 0.55 : 1)
            .onAppear { withAnimation(.easeInOut(duration: 0.9).repeatForever()) { on = true } }
    }
}

struct MediaCard: View {
    let artwork: String?
    let title: String
    var subtitle: String?
    var circle = false
    var width: CGFloat = 150
    @Environment(\.gridCard) private var gridCard

    var body: some View {
        let width = gridCard ? self.width : (self.width * ThemeLook.cardScale).rounded()
        VStack(alignment: circle ? .center : .leading, spacing: 0) {
            Artwork(url: artwork, radius: 6, circle: circle, pixels: Int(width * 3))
                .frame(width: width, height: width)
            Text(title)
                .mono(.titleSmall)
                .foregroundStyle(Mono.text)
                .lineLimit(circle ? 1 : 2)
                .multilineTextAlignment(circle ? .center : .leading)
                .frame(maxWidth: .infinity, alignment: circle ? .center : .leading)
                .padding(.top, ThemeLook.space(10))
            if let subtitle {
                Text(subtitle)
                    .mono(.bodySmall)
                    .foregroundStyle(Mono.muted)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: circle ? .center : .leading)
                    .padding(.top, 2)
            }
        }
        .frame(width: width)
        .contentShape(Rectangle())
    }
}

struct AlbumCard: View {
    let album: Album
    var showArtist = true
    var width: CGFloat = 150
    @Environment(Router.self) private var router

    var body: some View {
        Button { router.open(.album(album.id)) } label: {
            MediaCard(artwork: album.cover, title: album.title, subtitle: subtitle, width: width)
        }
        .buttonStyle(PressStyle())
    }

    private var subtitle: String {
        if showArtist { return album.artistLine }
        let type = album.isPlainAlbum ? nil : album.typeLabel
        return [album.year, type].compactMap { $0 }.joined(separator: " · ")
    }
}

struct ArtistCard: View {
    let artist: Artist
    var width: CGFloat = 130
    @Environment(Router.self) private var router

    var body: some View {
        Button { router.open(.artist(artist.id)) } label: {
            MediaCard(artwork: artist.avatar, title: artist.name, subtitle: String(localized: "Artist"), circle: true, width: width)
        }
        .buttonStyle(PressStyle())
    }
}

struct HScroller<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            LazyHStack(alignment: .top, spacing: ThemeLook.space(14)) { content }
                .padding(.horizontal, 20)
        }
        .scrollClipDisabled()
    }
}

struct Toast: View {
    let text: String

    var body: some View {
        Text(text)
            .mono(.labelLarge)
            .multilineTextAlignment(.center)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .modifier(ToastChrome())
    }
}

private struct ToastChrome: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 26, *), ThemeLook.glass {
            content.foregroundStyle(Mono.text).glassEffect(.regular, in: .capsule)
        } else {
            content
                .foregroundStyle(Mono.onText)
                .background(Mono.text, in: RoundedRectangle(cornerRadius: ThemeLook.radius(10), style: .continuous))
                .themedShadow(color: .black.opacity(0.3), radius: 10, y: 4)
        }
    }
}

extension View {
    func hideNavBar() -> some View {
        toolbar(.hidden, for: .navigationBar)
    }
}

struct DetailScaffold<Content: View>: View {
    var title: String
    var tint: Color
    var threshold: CGFloat
    @ViewBuilder let content: Content
    @State private var collapsed = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        GeometryReader { outer in
            let top = outer.safeAreaInsets.top
            let limit = threshold
            ScrollView {
                content
                    .environment(\.topInset, top)
                    .onGeometryChange(for: Bool.self) { -$0.frame(in: .named("detail")).minY / limit >= 0.85 } action: { collapsed = $0 }
            }
            .coordinateSpace(name: "detail")
            .ignoresSafeArea(edges: .top)
            .overlay(alignment: .top) {
                let barAlpha = collapsed ? 1.0 : 0.0
                HStack(spacing: 8) {
                    Button { dismiss() } label: {
                        Image(systemName: "chevron.backward")
                            .font(.system(size: 17, weight: .semibold))
                            .foregroundStyle(collapsed ? Mono.text : .white)
                            .frame(width: 36, height: 36)
                            .glassCircle(fallback: Color.black.opacity(0.35 * (1 - barAlpha)))
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(PressStyle(scale: 0.9))
                    Text(title)
                        .mono(.titleMedium)
                        .foregroundStyle(Mono.text)
                        .lineLimit(1)
                        .opacity(barAlpha)
                    Spacer()
                }
                .padding(.horizontal, 8)
                .frame(height: 56)
                .background((Appearance.shared.colors.light ? Mono.raised : tint.darken(0.72)).opacity(barAlpha).ignoresSafeArea(edges: .top))
                .animation(.easeOut(duration: 0.2), value: collapsed)
            }
        }
        .background(Mono.black)
        .hideNavBar()
    }
}

extension EnvironmentValues {
    @Entry var topInset: CGFloat = 0
    @Entry var gridCard = false
}

struct PlayCircle: View {
    let playing: Bool
    var color: Color
    var size: CGFloat = 56
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            ZStack {
                Circle().fill(color)
                PlayPauseIcon(playing: playing, color: color.contrasting, size: size * 0.5)
            }
            .frame(width: size, height: size)
            .themeGlow(color)
        }
        .buttonStyle(PressStyle(scale: 0.9))
    }
}
