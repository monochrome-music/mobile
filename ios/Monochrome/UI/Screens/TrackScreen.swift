import SwiftUI

private struct TrackPageData: Sendable {
    let track: Track
    let album: AlbumPage?
}

struct TrackScreen: View {
    let id: String
    @State private var state: Loadable<TrackPageData> = .loading
    @State private var attempt = 0
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Group {
            switch state {
            case .loading: pending { LoadingState() }
            case .failed(let m):
                pending { MessageState(icon: "wifi.exclamationmark", title: m, message: String(localized: "Check your connection and try again."), action: String(localized: "Retry")) { attempt += 1 } }
            case .ready(let p): TrackContent(track: p.track, album: p.album)
            }
        }
        .background(Mono.black)
        .hideNavBar()
        .task(id: attempt) {
            if case .ready = state { return }
            state = .loading
            do {
                let (t, a) = try await MenuStore.shared.trackPage(id)
                state = .ready(TrackPageData(track: t, album: a))
            } catch {
                state = .failed(String(localized: "Couldn't load this track"))
            }
        }
    }

    private func pending<C: View>(@ViewBuilder _ content: () -> C) -> some View {
        content()
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .overlay(alignment: .topLeading) {
                IconButton(icon: "chevron.backward", size: 18, frame: 44, glass: true) { dismiss() }
                    .padding(.leading, 4)
            }
    }
}

private struct TrackContent: View {
    let track: Track
    let album: AlbumPage?
    @Environment(AppModel.self) private var model
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @Environment(\.topInset) private var top
    @State private var accent: Color
    @State private var similar: [Track] = []

    init(track: Track, album: AlbumPage?) {
        self.track = track
        self.album = album
        _accent = State(initialValue: AccentExtractor.cached(track.cover) ?? Mono.defaultAccent)
    }

    var body: some View {
        let current = player.currentTrack?.id == track.id
        let liked = library.isLiked(track.id)
        let more = album?.tracks.filter { $0.id != track.id } ?? []
        DetailScaffold(title: track.title, tint: accent, threshold: 420) {
            LazyVStack(alignment: .leading, spacing: 0) {
                VStack(spacing: 0) {
                    GeometryReader { g in
                        let side = g.size.width * 0.68
                        Artwork(url: track.cover, radius: 8, pixels: 900)
                            .frame(width: side, height: side)
                            .themedShadow(color: accent.opacity(0.45), radius: 24, y: 8)
                            .pullGrow(rest: top + 64)
                            .frame(maxWidth: .infinity)
                    }
                    .aspectRatio(1 / 0.68, contentMode: .fit)
                    .padding(.bottom, 24)
                    HStack(spacing: 6) {
                        if track.explicit { ExplicitBadge() }
                        Text(track.title).mono(.headlineMedium).foregroundStyle(Mono.text).multilineTextAlignment(.center).lineLimit(3)
                    }
                    HStack(spacing: 0) {
                        ForEach(Array(track.artists.enumerated()), id: \.offset) { i, a in
                            Button { if !a.id.isEmpty { router.open(.artist(a.id)) } } label: {
                                Text(a.name + (i < track.artists.count - 1 ? ", " : "")).mono(.titleMedium).foregroundStyle(accent)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.top, 6)
                    if let albumId = track.albumId, let title = track.albumTitle ?? album?.album.title {
                        Button { router.open(.album(albumId)) } label: {
                            Text([title, album?.album.year].compactMap { $0 }.joined(separator: " · "))
                                .mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
                        }
                        .buttonStyle(.plain)
                        .padding(.top, 4)
                    }
                }
                .padding(.horizontal, 24)
                .padding(.top, top + 64)
                .padding(.bottom, 8)
                .frame(maxWidth: .infinity)
                .background {
                    ZStack {
                        SoftCover(url: track.cover).opacity(0.9)
                        LinearGradient(colors: [accent.opacity(0.55), .black.opacity(0.7), .black], startPoint: .top, endPoint: .bottom)
                    }.stretchy()
                }
                HStack(spacing: 0) {
                    IconButton(icon: liked ? "heart.fill" : "heart", size: 24, color: liked ? accent : Mono.muted, frame: 48) {
                        library.toggleLike(track)
                    }
                    .accessibilityLabel(liked ? String(localized: "Remove from Liked Songs") : String(localized: "Add to Liked Songs"))
                    DownloadButton(tracks: [track], size: 26, tint: accent)
                    ShareLink(item: MenuStore.link("track", track.id)) {
                        Image(systemName: "square.and.arrow.up").font(.system(size: 22)).foregroundStyle(Mono.muted).frame(width: 48, height: 48)
                    }
                    .accessibilityLabel("Share")
                    IconButton(icon: "quote.bubble", size: 22, color: Mono.muted, frame: 48) {
                        if !current { player.play([track], from: track.title) }
                        router.panel = .lyrics
                        router.playerExpanded = true
                    }
                    .accessibilityLabel("Lyrics")
                    Spacer()
                    PlayCircle(playing: current && player.playWhenReady, color: accent) {
                        if current { player.toggle() } else { player.play([track] + similar, from: track.title) }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                if !more.isEmpty {
                    SectionHeader(title: String(localized: "More from album"))
                    ForEach(Array(more.prefix(8).enumerated()), id: \.element.id) { i, t in
                        TrackRow(track: t) { player.play(more, start: i, from: album?.album.title) }
                    }
                }
                if !similar.isEmpty {
                    SectionHeader(title: String(localized: "Similar tracks"))
                    ForEach(Array(similar.enumerated()), id: \.element.id) { i, t in
                        TrackRow(track: t) { player.play(similar, start: i, from: track.title) }
                    }
                }
                Color.clear.frame(height: 24)
            }
        }
        .modifier(ExtractedAccent(url: track.cover, accent: $accent))
        .task(id: track.id) {
            let exclude = Set([track.id] + (album?.tracks.map(\.id) ?? []))
            similar = await model.data.similar(to: [track], excluding: exclude, limit: 10).filter { !MenuStore.shared.hides($0) }
        }
    }
}
