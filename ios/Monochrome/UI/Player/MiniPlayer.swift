import SwiftUI

struct MiniPlayer: View {
    @Environment(PlayerEngine.self) private var player
    @Environment(DeviceConnect.self) private var devices
    @Environment(Router.self) private var router
    @Environment(\.accent) private var accent
    @State private var drag: CGSize = .zero

    var body: some View {
        if let track = devices.remoteTrack ?? player.currentTrack {
            let style = ThemeLook.player
            let minimal = style == .minimal
            let radius: CGFloat = style == .docked ? 0 : ThemeLook.radius(minimal ? 8 : 10)
            ZStack(alignment: .bottom) {
                HStack(spacing: 0) {
                    Artwork(url: track.cover, radius: 5, pixels: 160)
                        .frame(width: minimal ? 32 : 44, height: minimal ? 32 : 44)
                        .padding(.trailing, minimal ? 10 : 12)
                    ZStack(alignment: .leading) {
                        VStack(alignment: .leading, spacing: 1) {
                            Text(track.title).mono(.titleSmall).foregroundStyle(.white).lineLimit(1)
                            if devices.remote != nil {
                                Label("Playing on \(devices.status.activeName ?? String(localized: "another device"))", systemImage: "hifispeaker.fill")
                                    .mono(.bodySmall)
                                    .foregroundStyle(.white)
                                    .lineLimit(1)
                            } else if !minimal || player.error != nil {
                                HStack(spacing: 0) {
                                    if track.explicit, player.error == nil { ExplicitBadge() }
                                    Text(player.error ?? track.artistLine)
                                        .mono(.bodySmall)
                                        .foregroundStyle(player.error != nil ? Mono.error : .white.opacity(0.7))
                                        .lineLimit(1)
                                }
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .id(track.id)
                        .transition(.asymmetric(
                            insertion: .offset(x: 40).combined(with: .opacity),
                            removal: .offset(x: -40).combined(with: .opacity)
                        ))
                    }
                    .clipped()
                    .animation(.spring(ratio: 0.9, stiffness: 400), value: track.id)
                    Button { player.toggle() } label: {
                        ZStack {
                            Spinner(color: .white.opacity(0.5), lineWidth: 2)
                                .frame(width: 36, height: 36)
                                .opacity(player.buffering && player.playWhenReady ? 1 : 0)
                            PlayPauseIcon(playing: devices.remote?.playing ?? player.playWhenReady, color: .white, size: minimal ? 20 : 24)
                        }
                        .frame(width: minimal ? 40 : 48, height: minimal ? 40 : 48)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressStyle(scale: 0.86))
                    Button { player.next() } label: {
                        Image(systemName: "forward.fill")
                            .font(.system(size: minimal ? 18 : 22))
                            .foregroundStyle(player.hasNext || devices.remote != nil ? .white : Mono.faint)
                            .frame(width: minimal ? 40 : 48, height: minimal ? 40 : 48)
                    }
                    .buttonStyle(PressStyle(scale: 0.86))
                    .disabled(!player.hasNext && devices.remote == nil)
                }
                .padding(.leading, 8)
                .padding(.trailing, 4)
                .frame(maxHeight: .infinity)
                MiniProgress()
                    .padding(.horizontal, 10)
            }
            .frame(height: minimal ? 46 : 60)
            .background(accent.darken(0.78), in: RoundedRectangle(cornerRadius: radius, style: .continuous))
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .themeGlow(accent, radius: 14)
            .contentShape(Rectangle())
            .offset(x: drag.width * 0.25, y: min(0, drag.height) * 0.25)
            .onTapGesture { expand() }
            .gesture(
                DragGesture(minimumDistance: 10)
                    .onChanged { drag = $0.translation }
                    .onEnded { v in
                        let dx = v.translation.width, dy = v.translation.height
                        if dy < -60 && abs(dy) > abs(dx) { expand() }
                        else if dx < -120 { player.next() }
                        else if dx > 120 { player.previous() }
                        withAnimation(.spring(ratio: 0.8, stiffness: 500)) { drag = .zero }
                    }
            )
            .padding(.horizontal, style == .docked ? 0 : minimal ? 16 : 8)
        }
    }

    private func expand() {
        withAnimation(.spring(ratio: 0.9, stiffness: 380)) { router.playerExpanded = true }
    }
}

private struct MiniProgress: View {
    @Environment(PlayerEngine.self) private var player
    @Environment(DeviceConnect.self) private var devices

    var body: some View {
        TimelineView(.periodic(from: .now, by: 0.25)) { ctx in
            let f = fraction(ctx.date)
            GeometryReader { g in
                ZStack(alignment: .leading) {
                    Rectangle().fill(.white.opacity(0.15))
                    Rectangle().fill(.white).frame(width: g.size.width * f)
                }
            }
            .frame(height: 2)
            .environment(\.layoutDirection, .leftToRight)
        }
    }

    private func fraction(_ date: Date) -> Double {
        if let r = devices.remote {
            return r.duration > 0 ? min(max(devices.remotePosition(r, at: date) / r.duration, 0), 1) : 0
        }
        let d = Double(max(player.durationMs, 1))
        return player.durationMs > 0 ? min(max(player.positionMs() / d, 0), 1) : 0
    }
}

@available(iOS 26.1, *)
struct AccessoryPlayer: View {
    @Environment(PlayerEngine.self) private var player
    @Environment(DeviceConnect.self) private var devices
    @Environment(Router.self) private var router
    @Environment(\.tabViewBottomAccessoryPlacement) private var placement
    @State private var drag: CGFloat = 0

    var body: some View {
        if let track = devices.remoteTrack ?? player.currentTrack {
            let inline = placement == .inline
            HStack(spacing: 10) {
                Artwork(url: track.cover, radius: inline ? 4 : 6, pixels: 120)
                    .frame(width: inline ? 26 : 34, height: inline ? 26 : 34)
                VStack(alignment: .leading, spacing: 0) {
                    Text(track.title).mono(.titleSmall).foregroundStyle(Mono.text).lineLimit(1)
                    if !inline {
                        HStack(spacing: 0) {
                            if track.explicit, devices.remote == nil, player.error == nil { ExplicitBadge() }
                            Text(devices.remote != nil ? String(localized: "Playing on \(devices.status.activeName ?? String(localized: "another device"))") : player.error ?? track.artistLine)
                                .mono(.bodySmall)
                                .foregroundStyle(player.error != nil ? Mono.error : Mono.muted)
                                .lineLimit(1)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .id(track.id)
                .transition(.opacity)
                Button { player.toggle() } label: {
                    ZStack {
                        Spinner(color: Mono.muted, lineWidth: 2)
                            .frame(width: 28, height: 28)
                            .opacity(player.buffering && player.playWhenReady ? 1 : 0)
                        PlayPauseIcon(playing: devices.remote?.playing ?? player.playWhenReady, color: Mono.text, size: 20)
                    }
                    .frame(width: 38, height: 38)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressStyle(scale: 0.86))
                if !inline {
                    Button { player.next() } label: {
                        Image(systemName: "forward.fill")
                            .font(.system(size: 18))
                            .foregroundStyle(player.hasNext || devices.remote != nil ? Mono.text : Mono.faint)
                            .frame(width: 38, height: 38)
                    }
                    .buttonStyle(PressStyle(scale: 0.86))
                    .disabled(!player.hasNext && devices.remote == nil)
                }
            }
            .padding(.leading, inline ? 10 : 8)
            .padding(.trailing, 6)
            .animation(.spring(ratio: 0.9, stiffness: 400), value: track.id)
            .contentShape(Rectangle())
            .offset(x: drag * 0.2)
            .onTapGesture { expand() }
            .gesture(
                DragGesture(minimumDistance: 12)
                    .onChanged { drag = $0.translation.width }
                    .onEnded { v in
                        let dx = v.translation.width, dy = v.translation.height
                        if dy < -40 && abs(dy) > abs(dx) { expand() }
                        else if dx < -100 { player.next() }
                        else if dx > 100 { player.previous() }
                        withAnimation(.spring(ratio: 0.8, stiffness: 500)) { drag = 0 }
                    }
            )
        }
    }

    private func expand() {
        withAnimation(.spring(ratio: 0.9, stiffness: 380)) { router.playerExpanded = true }
    }
}
