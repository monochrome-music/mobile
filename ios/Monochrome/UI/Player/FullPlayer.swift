import SwiftUI

@MainActor
@Observable
final class ArtSwipe {
    var offset: CGFloat = 0
    var pending: Track?
    var swiped = false
    var stride: CGFloat = 1
    @ObservationIgnored private var pendingTask: Task<Void, Never>?

    func drag(_ raw: CGFloat, hasPrev: Bool, hasNext: Bool) {
        let blocked = (raw > 0 && !hasPrev) || (raw < 0 && !hasNext)
        offset = blocked ? raw * 0.3 : raw
    }

    func end(velocity: CGFloat, player: PlayerEngine) {
        let x = offset
        let next = player.nextTrack, prev = player.previousTrack
        let goNext = next != nil && (x < -stride * 0.28 || (velocity < -900 && x < 0))
        let goPrev = prev != nil && (x > stride * 0.28 || (velocity > 900 && x > 0))
        guard goNext || goPrev else {
            withAnimation(.spring(ratio: 0.8, stiffness: 420)) { offset = 0 }
            return
        }
        let target = goNext ? next : prev
        withAnimation(.spring(ratio: 1, stiffness: 700), completionCriteria: .logicallyComplete) {
            offset = goNext ? -stride : stride
        } completion: {
            self.swiped = true
            self.pending = target
            var tx = Transaction()
            tx.disablesAnimations = true
            withTransaction(tx) { self.offset = 0 }
            if goNext { player.skipNextItem() } else { player.skipPreviousItem() }
            self.pendingTask?.cancel()
            self.pendingTask = Task {
                try? await Task.sleep(for: .milliseconds(1500))
                guard !Task.isCancelled else { return }
                self.pending = nil
                self.swiped = false
            }
        }
    }

    func trackChanged(_ id: String?) {
        guard let p = pending, p.id == id else { return }
        pending = nil
        pendingTask?.cancel()
        pendingTask = Task {
            try? await Task.sleep(for: .milliseconds(100))
            guard !Task.isCancelled else { return }
            self.swiped = false
        }
    }
}

struct FullPlayer: View {
    @Environment(PlayerEngine.self) private var player
    @Environment(DeviceConnect.self) private var devices
    @Environment(Router.self) private var router
    @Environment(\.accent) private var accent
    @Namespace private var ns
    @State private var dragY: CGFloat = 0
    @State private var axis: Axis?
    @State private var swipe = ArtSwipe()
    @State private var artScale: CGFloat = 1

    var body: some View {
        if let track = devices.remoteTrack ?? player.currentTrack {
            GeometryReader { geo in
                ZStack {
                    Color.black
                    AnimatedBackdrop(artwork: track.cover, accent: accent, playing: player.isPlaying)
                    VStack(spacing: 0) {
                        TopBar(track: track)
                        panels(track)
                            .frame(maxHeight: .infinity)
                        if let remote = devices.remote {
                            RemoteCard(remote: remote)
                        } else {
                            SeekBar()
                        }
                        Controls()
                        HStack {
                            ToggleIcon(icon: "quote.bubble", active: router.panel == .lyrics) { switchPanel(.lyrics) }
                            Spacer()
                            PlaybackQuickControls()
                            Spacer()
                            HStack(spacing: 0) {
                                DevicesButton()
                                ToggleIcon(icon: "list.bullet", active: router.panel == .queue) { switchPanel(.queue) }
                            }
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 8)
                    }
                    .padding(.top, geo.safeAreaInsets.top)
                    .padding(.bottom, max(geo.safeAreaInsets.bottom - 8, 8))
                    FloatingArt(track: track, swipe: swipe, ns: ns, compact: router.panel != .art)
                }
                .clipShape(RoundedRectangle(cornerRadius: dragY > 0 ? 28 : 0, style: .continuous))
                .offset(y: dragY)
                .gesture(dragGesture, including: router.panel == .art ? .all : .subviews)
                .ignoresSafeArea()
            }
            .onChange(of: player.playWhenReady, initial: true) { _, on in
                withAnimation(.spring(ratio: 0.6, stiffness: 220)) { artScale = on ? 1 : 0.86 }
            }
            .onChange(of: track.id) { _, id in swipe.trackChanged(id) }
            .environment(\.artScale, artScale)
        }
    }

    private func switchPanel(_ p: PlayerPanel) {
        withAnimation(.spring(ratio: 0.86, stiffness: 340)) {
            router.panel = router.panel == p ? .art : p
        }
    }

    @ViewBuilder private func panels(_ track: Track) -> some View {
        ZStack {
            switch router.panel {
            case .art:
                VStack(spacing: 0) {
                    ArtPanel(swipe: swipe, ns: ns, compact: false)
                    TitleRow(track: track, ns: ns)
                }
                .transition(.asymmetric(
                    insertion: .opacity.animation(.easeOut(duration: 0.26).delay(0.07)).combined(with: .scale(scale: 0.97).animation(.easeOut(duration: 0.32))),
                    removal: .opacity.animation(.easeOut(duration: 0.11)).combined(with: .offset(y: 30).animation(.easeIn(duration: 0.18)))
                ))
            case .lyrics:
                VStack(spacing: 0) {
                    CompactHeader(track: track, ns: ns)
                    LyricsPanel(track: track)
                }
                .transition(panelTransition)
            case .queue:
                VStack(spacing: 0) {
                    CompactHeader(track: track, ns: ns)
                    QueuePanel()
                }
                .transition(panelTransition)
            }
        }
    }

    private var panelTransition: AnyTransition {
        .asymmetric(
            insertion: .opacity.animation(.easeOut(duration: 0.26).delay(0.07)).combined(with: .offset(y: 44).animation(.spring(ratio: 0.9, stiffness: 300))),
            removal: .opacity.animation(.easeOut(duration: 0.11)).combined(with: .scale(scale: 0.98).animation(.easeIn(duration: 0.18)))
        )
    }

    private var dragGesture: some Gesture {
        DragGesture(minimumDistance: 12, coordinateSpace: .global)
            .onChanged { v in
                if axis == nil {
                    axis = abs(v.translation.width) > abs(v.translation.height) ? .horizontal : .vertical
                }
                if axis == .horizontal {
                    swipe.drag(v.translation.width, hasPrev: player.previousTrack != nil, hasNext: player.nextTrack != nil)
                } else {
                    dragY = max(0, v.translation.height)
                }
            }
            .onEnded { v in
                defer { axis = nil }
                if axis == .horizontal {
                    swipe.end(velocity: v.velocity.width, player: player)
                } else if dragY > 160 || v.velocity.height > 2200 {
                    withAnimation(.easeIn(duration: 0.24)) { router.playerExpanded = false }
                    Task { try? await Task.sleep(for: .milliseconds(300)); dragY = 0 }
                } else {
                    withAnimation(.spring(ratio: 1, stiffness: 500)) { dragY = 0 }
                }
            }
    }
}

extension EnvironmentValues {
    @Entry var artScale: CGFloat = 1
}

private struct TopBar: View {
    let track: Track
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router

    var body: some View {
        HStack(spacing: 0) {
            IconButton(icon: "chevron.down", size: 22, color: .white, frame: 48, glass: true) {
                withAnimation { router.playerExpanded = false }
            }
            Button {
                if let id = track.albumId { router.open(.album(id)) }
            } label: {
                VStack(spacing: 1) {
                    Text("PLAYING FROM").mono(.labelSmall).foregroundStyle(.white.opacity(0.6))
                    Text(source).mono(.labelLarge).foregroundStyle(.white).lineLimit(1)
                    if player.radioLoading { RadioLoadingLabel(size: .labelSmall) }
                }
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(.plain)
            .disabled(track.albumId == nil)
            IconButton(icon: "ellipsis", size: 20, color: .white, frame: 48, glass: true) { router.trackMenu = track }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 4)
    }

    private var source: String {
        switch player.currentSource {
        case .auto: player.radio?.name ?? String(localized: "Autoplay")
        case .queue: String(localized: "Your queue")
        case .context: player.currentFrom ?? track.albumTitle ?? track.artistLine
        }
    }
}

struct ArtSlotKey: PreferenceKey {
    static let defaultValue: CGRect = .zero
    static func reduce(value: inout CGRect, nextValue: () -> CGRect) {
        let n = nextValue()
        if n != .zero { value = n }
    }
}

private struct ArtPanel: View {
    let swipe: ArtSwipe
    let ns: Namespace.ID
    let compact: Bool
    @Environment(\.artScale) private var scale
    @Environment(Router.self) private var router

    var body: some View {
        GeometryReader { g in
            let side = min(g.size.width - 56, g.size.height)
            Color.clear
                .frame(width: side * scale, height: side * scale)
                .matchedGeometryEffect(id: "art", in: ns, isSource: router.panel == .art)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .onAppear { swipe.stride = side + 24 }
                .onChange(of: side) { _, s in swipe.stride = s + 24 }
        }
    }
}

private struct FloatingArt: View {
    let track: Track
    let swipe: ArtSwipe
    let ns: Namespace.ID
    let compact: Bool
    @Environment(PlayerEngine.self) private var player

    var body: some View {
        let shown = swipe.pending ?? track
        let dragging = swipe.offset != 0
        let radius: CGFloat = compact ? 6 : Appearance.shared.squareCovers ? 0 : 10
        GeometryReader { g in
            ZStack {
                if !compact, swipe.pending == nil {
                    if let prev = player.previousTrack {
                        neighbor(prev, radius: radius).offset(x: swipe.offset - swipe.stride).opacity(dragging ? 1 : 0)
                    }
                    if let next = player.nextTrack {
                        neighbor(next, radius: radius).offset(x: swipe.offset + swipe.stride).opacity(dragging ? 1 : 0)
                    }
                }
                ZStack {
                    Artwork(url: shown.cover, radius: radius, pixels: 1200)
                        .id(shown.id)
                        .transition(swipe.swiped ? .identity : .opacity.animation(.easeInOut(duration: 0.3)))
                }
                .clipShape(ThemeLook.coverShape(circle: false, radius: radius))
                .themedShadow(color: .black.opacity(compact ? 0.25 : 0.45), radius: compact ? 8 : 28, y: compact ? 4 : 14)
                .offset(x: swipe.offset)
            }
            .frame(width: g.size.width, height: g.size.height)
        }
        .matchedGeometryEffect(id: "art", in: ns, isSource: false)
        .allowsHitTesting(false)
    }

    private func neighbor(_ t: Track, radius: CGFloat) -> some View {
        Artwork(url: t.cover, radius: radius, pixels: 1200)
            .themedShadow(color: .black.opacity(0.4), radius: 20, y: 10)
    }
}

private struct CompactHeader: View {
    let track: Track
    let ns: Namespace.ID
    @Environment(Router.self) private var router

    var body: some View {
        HStack(spacing: 14) {
            Color.clear
                .frame(width: 52, height: 52)
                .matchedGeometryEffect(id: "art", in: ns, isSource: router.panel != .art)
            VStack(alignment: .leading, spacing: 2) {
                Text(track.title).mono(.titleMedium).foregroundStyle(.white).lineLimit(1)
                    .matchedGeometryEffect(id: "title", in: ns)
                HStack(spacing: 0) {
                    if track.explicit { ExplicitBadge() }
                    Text(track.artistLine).mono(.bodyMedium).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
                }
                .matchedGeometryEffect(id: "artist", in: ns)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            LikeButton(track: track)
                .matchedGeometryEffect(id: "like", in: ns)
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 8)
    }
}

private struct TitleRow: View {
    let track: Track
    let ns: Namespace.ID
    @Environment(Router.self) private var router

    var body: some View {
        HStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                MarqueeText(text: track.title, style: .headlineSmall)
                    .matchedGeometryEffect(id: "title", in: ns)
                Button {
                    if let a = track.artists.first(where: { !$0.id.isEmpty }) { router.open(.artist(a.id)) }
                } label: {
                    HStack(spacing: 0) {
                        if track.explicit { ExplicitBadge() }
                        DownloadMark(trackId: track.id, size: 14)
                        Text(track.artistLine).mono(.bodyLarge).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
                    }
                }
                .buttonStyle(.plain)
                .matchedGeometryEffect(id: "artist", in: ns)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            LikeButton(track: track)
                .matchedGeometryEffect(id: "like", in: ns)
        }
        .padding(.leading, 28)
        .padding(.trailing, 16)
        .padding(.top, 8)
    }
}

struct MarqueeText: View {
    let text: String
    let style: MonoTextStyle
    @State private var textWidth: CGFloat = 0
    @State private var boxWidth: CGFloat = 0
    @State private var animate = false

    var body: some View {
        let overflow = textWidth > boxWidth + 1 && boxWidth > 0
        let gap: CGFloat = 48
        Text(text).mono(style).foregroundStyle(.white).lineLimit(1).hidden()
            .frame(maxWidth: .infinity, alignment: .leading)
            .overlay(alignment: .leading) {
                HStack(spacing: gap) {
                    label
                    if overflow { label }
                }
                .offset(x: animate && overflow ? -(textWidth + gap) : 0)
                .fixedSize()
            }
            .background(GeometryReader { g in Color.clear.onAppear { boxWidth = g.size.width }.onChange(of: g.size.width) { _, w in boxWidth = w } })
            .clipped()
            .mask(LinearGradient(stops: overflow ? [.init(color: .clear, location: 0), .init(color: .black, location: 0.03), .init(color: .black, location: 0.92), .init(color: .clear, location: 1)] : [.init(color: .black, location: 0), .init(color: .black, location: 1)], startPoint: .leading, endPoint: .trailing))
            .task(id: "\(text)|\(overflow)") {
                animate = false
                guard overflow else { return }
                try? await Task.sleep(for: .milliseconds(2500))
                guard !Task.isCancelled else { return }
                withAnimation(.linear(duration: Double(textWidth + gap) / 32).delay(0).repeatForever(autoreverses: false)) { animate = true }
            }
    }

    private var label: some View {
        Text(text).mono(style).foregroundStyle(.white).lineLimit(1).fixedSize()
            .background(GeometryReader { g in Color.clear.onAppear { textWidth = g.size.width }.onChange(of: g.size.width) { _, w in textWidth = w } })
    }
}

struct LikeButton: View {
    let track: Track
    @Environment(LibraryStore.self) private var library

    var body: some View {
        let liked = library.isLiked(track.id)
        Button {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            library.toggleLike(track)
        } label: {
            Image(systemName: liked ? "heart.fill" : "heart")
                .font(.system(size: 24, weight: .medium))
                .foregroundStyle(liked ? .white : .white.opacity(0.7))
                .scaleEffect(liked ? 1 : 0.9)
                .animation(.spring(ratio: 0.35, stiffness: 600), value: liked)
                .frame(width: 48, height: 48)
                .contentTransition(.symbolEffect(.replace))
        }
        .buttonStyle(.plain)
    }
}

struct ToggleIcon: View {
    let icon: String
    let active: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            ZStack(alignment: .bottom) {
                Image(systemName: icon)
                    .font(.system(size: 21, weight: .medium))
                    .foregroundStyle(active ? .white : .white.opacity(0.55))
                    .frame(width: 48, height: 48)
                Circle().fill(.white).frame(width: 4, height: 4).padding(.bottom, 2).opacity(active ? 1 : 0)
            }
        }
        .buttonStyle(PressStyle(scale: 0.88))
        .animation(.easeOut(duration: 0.2), value: active)
    }
}

private struct Controls: View {
    @Environment(PlayerEngine.self) private var player
    @Environment(DeviceConnect.self) private var devices
    @State private var pressed = false

    var body: some View {
        VStack(spacing: 4) {
            HStack {
                ToggleIcon(icon: "shuffle", active: player.shuffle) { player.toggleShuffle() }
                Spacer()
                Button { player.previous() } label: {
                    Image(systemName: "backward.fill").font(.system(size: 30)).foregroundStyle(.white).frame(width: 60, height: 60)
                }
                .buttonStyle(PressStyle(scale: 0.86))
                Spacer()
                PlayButton()
                Spacer()
                Button { player.next() } label: {
                    Image(systemName: "forward.fill").font(.system(size: 30))
                        .foregroundStyle(.white.opacity(player.hasNext || devices.remote != nil ? 1 : 0.3)).frame(width: 60, height: 60)
                }
                .buttonStyle(PressStyle(scale: 0.86))
                .disabled(!player.hasNext && devices.remote == nil)
                Spacer()
                ToggleIcon(icon: player.repeatMode == .one ? "repeat.1" : "repeat", active: player.repeatMode != .off) { player.cycleRepeat() }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 4)
            .environment(\.layoutDirection, .leftToRight)
            if let error = player.error {
                Text("\(error) · tap play to retry")
                    .mono(.bodySmall)
                    .foregroundStyle(Mono.error)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 28)
            }
        }
    }
}

private struct PlayButton: View {
    @Environment(PlayerEngine.self) private var player
    @Environment(DeviceConnect.self) private var devices

    var body: some View {
        let playing = devices.remote?.playing ?? player.playWhenReady
        Button { player.toggle() } label: {
            ZStack {
                Circle().fill(.white)
                Spinner(color: .black.opacity(0.25), lineWidth: 3)
                    .frame(width: 70, height: 70)
                    .opacity(player.buffering && player.playWhenReady ? 1 : 0)
                    .animation(.easeInOut(duration: 0.25), value: player.buffering && player.playWhenReady)
                PlayPauseIcon(playing: playing, color: .black, size: 38)
            }
            .frame(width: 76, height: 76)
        }
        .buttonStyle(SquishStyle())
    }
}

struct SquishStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.9 : 1)
            .animation(.spring(ratio: 0.55, stiffness: 600), value: configuration.isPressed)
    }
}

struct Spinner: View {
    var color: Color
    var lineWidth: CGFloat = 2
    @State private var spin = false

    var body: some View {
        Circle()
            .trim(from: 0, to: 0.72)
            .stroke(color, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
            .rotationEffect(.degrees(spin ? 360 : 0))
            .onAppear { withAnimation(.linear(duration: 0.9).repeatForever(autoreverses: false)) { spin = true } }
    }
}
