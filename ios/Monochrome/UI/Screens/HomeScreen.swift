import SwiftUI

private let songRowHeight: CGFloat = 62

struct HomeScreen: View {
    @Environment(LibraryStore.self) private var library
    @Environment(HomeFeedStore.self) private var feed
    @Environment(Router.self) private var router
    @State private var tab = 0
    @State private var genre = ""
    @AppStorage(HomePrefs.songs) private var showSongs = true
    @AppStorage(HomePrefs.albums) private var showAlbums = true
    @AppStorage(HomePrefs.artists) private var showArtists = true
    @AppStorage(HomePrefs.jump) private var showJump = true
    @AppStorage(HomePrefs.picks) private var showPicks = true

    private var hasActivity: Bool {
        let s = library.state
        return !s.history.isEmpty || !s.liked.isEmpty || !s.playlists.isEmpty
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                header
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        Chip(text: String(localized: "Home"), selected: tab == 0) { tab = 0 }
                        Chip(text: String(localized: "Explore"), selected: tab == 1) { tab = 1 }
                        if showPicks { Chip(text: String(localized: "Editor's picks"), selected: tab == 2) { tab = 2 } }
                        Chip(text: String(localized: "Podcasts"), selected: false) { router.open(.podcasts) }
                        Chip(text: String(localized: "Unreleased Music"), selected: false) { router.open(.unreleased) }
                    }
                    .padding(.horizontal, 16)
                }
                .scrollClipDisabled()
                .padding(.top, 4)
                .padding(.bottom, 8)
                if tab == 0 { homeContent } else if tab == 1 { exploreContent } else { EditorsPicks() }
                Color.clear.frame(height: 24)
            }
        }
        .scrollIndicators(.hidden)
        .background(Mono.black)
        .hideNavBar()
        .task(id: "\(hasActivity)|\(tab)") { if hasActivity && tab == 0 { feed.ensure() } }
        .task(id: "\(tab)|\(genre)") {
            guard tab == 1 else { return }
            feed.ensureGenres()
            feed.ensureExplore(genre.isEmpty ? nil : genre)
        }
        .onChange(of: showPicks) { if !showPicks && tab == 2 { tab = 0 } }
    }

    private var header: some View {
        HStack(spacing: 0) {
            Text(greeting).mono(.headlineLarge).foregroundStyle(Mono.text).frame(maxWidth: .infinity, alignment: .leading)
            IconButton(icon: "clock.arrow.circlepath", size: 20, frame: 44, glass: true) { router.open(.collection(.history)) }
            IconButton(icon: "gearshape", size: 20, frame: 44, glass: true) { router.open(.settings) }
        }
        .padding(.leading, 20)
        .padding(.trailing, 8)
        .padding(.top, 16)
        .padding(.bottom, 8)
    }

    private var greeting: String {
        switch Calendar.current.component(.hour, from: .now) {
        case 5...11: String(localized: "Good morning")
        case 12...17: String(localized: "Good afternoon")
        default: String(localized: "Good evening")
        }
    }

    @ViewBuilder private var homeContent: some View {
        let shortcuts = shortcuts
        if !shortcuts.isEmpty {
            Grid(horizontalSpacing: 8, verticalSpacing: 8) {
                ForEach(Array(stride(from: 0, to: shortcuts.count, by: 2)), id: \.self) { i in
                    GridRow {
                        ShortcutTile(item: shortcuts[i])
                        if i + 1 < shortcuts.count { ShortcutTile(item: shortcuts[i + 1]) } else { Color.clear.frame(height: 56) }
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
        }
        if !hasActivity {
            Welcome()
        } else {
            let jump = jumpItems
            if showJump && !jump.isEmpty {
                ShelfHeader(title: String(localized: "Jump back in"), icon: library.state.recents.isEmpty ? nil : "trash") { library.clearRecents() }
                HScroller {
                    ForEach(jump) { j in
                        Button(action: j.action) {
                            MediaCard(artwork: j.artwork, title: j.title, subtitle: j.subtitle, circle: j.circle, width: 140)
                        }
                        .buttonStyle(PressStyle())
                    }
                }
            }
            if showSongs {
                ShelfHeader(title: String(localized: "Recommended songs"), icon: "arrow.clockwise", enabled: !feed.songs.loading) { feed.refreshSongs() }
                SongsShelf(shelf: feed.songs, empty: String(localized: "No song recommendations found."), failed: String(localized: "Failed to load song recommendations."), from: String(localized: "Recommended songs"))
            }
            if showAlbums {
                ShelfHeader(title: String(localized: "Recommended albums"), icon: "arrow.clockwise", enabled: !feed.albums.loading) { feed.refreshAlbums() }
                AlbumsShelf(shelf: feed.albums, empty: String(localized: "Tell us more about what you like so we can recommend albums!"), failed: String(localized: "Failed to load album recommendations."))
            }
            if showArtists {
                ShelfHeader(title: String(localized: "Recommended artists"), icon: "arrow.clockwise", enabled: !feed.artists.loading) { feed.refreshArtists() }
                ArtistsShelf(shelf: feed.artists, empty: String(localized: "Listen to more music to get artist recommendations."), failed: String(localized: "Failed to load artist recommendations."))
            }
        }
    }

    @ViewBuilder private var exploreContent: some View {
        let data = feed.explore[genre] ?? ExploreShelves()
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                Chip(text: String(localized: "All"), selected: genre.isEmpty) { genre = "" }
                ForEach(feed.genres) { g in Chip(text: g.name, selected: false) { router.open(.genre(g.id, g.name)) } }
            }
            .padding(.horizontal, 16)
        }
        .padding(.top, 4)
        ShelfHeader(title: String(localized: "New & Noteworthy"))
        AlbumsShelf(shelf: data.newAlbums, empty: String(localized: "No new releases found."), failed: String(localized: "Failed to load new releases."))
        ShelfHeader(title: String(localized: "Trending Tracks"))
        SongsShelf(shelf: data.tracks, empty: String(localized: "No trending tracks found."), failed: String(localized: "Failed to load trending tracks."), from: String(localized: "Trending Tracks"))
        ShelfHeader(title: String(localized: "Trending Albums"))
        AlbumsShelf(shelf: data.albums, empty: String(localized: "No trending albums found."), failed: String(localized: "Failed to load trending albums."))
    }

    private var shortcuts: [Shortcut] {
        let s = library.state
        var out: [Shortcut] = []
        if !s.liked.isEmpty {
            out.append(Shortcut(id: "liked", title: String(localized: "Liked Songs"), artwork: nil, liked: true) { router.open(.collection(.liked)) })
        }
        var seen = Set<String>()
        let recent = s.history.map(\.value).filter { t in t.albumId.map { seen.insert($0).inserted } ?? false }
        for t in recent.prefix(s.liked.isEmpty ? 6 : 5) {
            out.append(Shortcut(id: "a" + (t.albumId ?? t.id), title: t.albumTitle ?? t.title, artwork: CoverStore.shared.display(t.artwork, album: t.albumId), liked: false) {
                if let id = t.albumId { router.open(.album(id)) }
            })
        }
        return out
    }

    private var jumpItems: [JumpItem] {
        let s = library.state
        let fromRecents = s.recents.map { r in
            let own = r.kind == .playlist ? library.playlist(r.id) : nil
            let subtitle = switch r.kind {
            case .album: r.subtitle?.nilIfEmpty ?? String(localized: "Album")
            case .artist: String(localized: "Artist")
            case .mix: String(localized: "Mix")
            case .playlist: String(localized: "Playlist")
            }
            return JumpItem(
                id: "\(r.kind.rawValue):\(r.id)", title: own?.name ?? (r.kind == .mix ? savedMixTitle(id: r.id, title: r.title) : r.title), subtitle: subtitle,
                artwork: own.map { $0.cover ?? $0.images.first } ?? CoverStore.shared.display(r.artwork, album: r.kind == .album ? r.id : nil), circle: r.kind == .artist
            ) {
                switch r.kind {
                case .album: router.open(.album(r.id))
                case .artist: router.open(.artist(r.id))
                case .mix: router.open(.mix(r.id))
                default: router.open(.playlist(r.id))
                }
            }
        }
        let seen = Set(fromRecents.map(\.id))
        let extra = s.playlists.sorted { $0.updatedAt > $1.updatedAt }.filter { !seen.contains("playlist:\($0.id)") }.map { p in
            JumpItem(id: "playlist:\(p.id)", title: p.name, subtitle: String(localized: "Playlist"), artwork: p.cover ?? p.images.first, circle: false) {
                router.open(.playlist(p.id))
            }
        }
        return Array((fromRecents + extra).prefix(12))
    }
}

private struct Shortcut: Identifiable {
    let id: String
    let title: String
    let artwork: String?
    let liked: Bool
    let action: () -> Void
}

private struct JumpItem: Identifiable {
    let id: String
    let title: String
    let subtitle: String
    let artwork: String?
    let circle: Bool
    let action: () -> Void
}

struct Chip: View {
    let text: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(text)
                .mono(.labelLarge)
                .foregroundStyle(selected ? Mono.black : Mono.text)
                .lineLimit(1)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                .glassChip(selected: selected)
        }
        .buttonStyle(PressStyle())
        .animation(.easeOut(duration: 0.18), value: selected)
    }
}

struct ShelfHeader: View {
    let title: String
    var icon: String?
    var enabled = true
    var action: () -> Void = {}

    var body: some View {
        HStack {
            Text(title).mono(.titleLarge).foregroundStyle(Mono.text).frame(maxWidth: .infinity, alignment: .leading)
            if let icon {
                IconButton(icon: icon, size: 17, color: enabled ? Mono.muted : Mono.faint, frame: 40, action: action)
                    .disabled(!enabled)
            }
        }
        .frame(height: 40)
        .padding(.leading, 20)
        .padding(.trailing, 8)
        .padding(.top, 24)
        .padding(.bottom, 8)
    }
}

private struct ShelfPlaceholder: View {
    let text: String

    var body: some View {
        Text(text)
            .mono(.bodyMedium)
            .foregroundStyle(Mono.muted)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
    }
}

private extension Shelf {
    var pending: Bool { items.isEmpty && (loading || at == .distantPast) && !failed }
}

struct SongsShelf: View {
    let shelf: Shelf<Track>
    let empty: String
    let failed: String
    let from: String
    @Environment(PlayerEngine.self) private var player

    var body: some View {
        if shelf.pending {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(0..<4, id: \.self) { _ in
                    HStack(spacing: 14) {
                        Skeleton(radius: 4).frame(width: 48, height: 48)
                        VStack(alignment: .leading, spacing: 8) {
                            Skeleton(radius: 3).frame(width: 180, height: 14)
                            Skeleton(radius: 3).frame(width: 110, height: 11)
                        }
                    }
                    .frame(height: songRowHeight)
                }
            }
            .padding(.horizontal, 20)
        } else if shelf.items.isEmpty {
            ShelfPlaceholder(text: shelf.failed ? failed : empty)
        } else {
            let tracks = shelf.items
            let columns = stride(from: 0, to: tracks.count, by: 4).map { Array(tracks.indices[$0..<min($0 + 4, tracks.count)]) }
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 0) {
                    ForEach(columns, id: \.self) { col in
                        VStack(spacing: 0) {
                            ForEach(col, id: \.self) { i in
                                TrackRow(track: tracks[i]) { player.play(tracks, start: i, from: from) }
                                    .frame(width: 320, height: songRowHeight)
                            }
                        }
                        .frame(height: songRowHeight * 4, alignment: .top)
                    }
                }
                .scrollTargetLayout()
            }
            .frame(height: songRowHeight * 4)
            .scrollTargetBehavior(.viewAligned)
        }
    }
}

struct AlbumsShelf: View {
    let shelf: Shelf<Album>
    let empty: String
    let failed: String

    var body: some View {
        if shelf.pending {
            CardSkeletons(width: 150, circle: false)
        } else if shelf.items.isEmpty {
            ShelfPlaceholder(text: shelf.failed ? failed : empty)
        } else {
            HScroller { ForEach(shelf.items) { AlbumCard(album: $0) } }
        }
    }
}

struct ArtistsShelf: View {
    let shelf: Shelf<Artist>
    let empty: String
    let failed: String

    var body: some View {
        if shelf.pending {
            CardSkeletons(width: 130, circle: true)
        } else if shelf.items.isEmpty {
            ShelfPlaceholder(text: shelf.failed ? failed : empty)
        } else {
            HScroller { ForEach(shelf.items) { ArtistCard(artist: $0) } }
        }
    }
}

private struct CardSkeletons: View {
    let width: CGFloat
    let circle: Bool

    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            ForEach(0..<3, id: \.self) { _ in
                VStack(alignment: circle ? .center : .leading, spacing: 0) {
                    Skeleton(radius: circle ? width / 2 : 6).frame(width: width, height: width)
                    Skeleton(radius: 3).frame(width: width * 0.7, height: 13).padding(.top, 10)
                    if !circle { Skeleton(radius: 3).frame(width: width * 0.45, height: 11).padding(.top, 6) }
                }
            }
        }
        .padding(.horizontal, 20)
        .frame(minWidth: 0, maxWidth: .infinity, alignment: .leading)
        .clipped()
    }
}

private struct ShortcutTile: View {
    let item: Shortcut

    var body: some View {
        Button(action: item.action) {
            HStack(spacing: 0) {
                if item.liked {
                    LinearGradient(colors: [Color(hex: 0x3A3A3A), Color(hex: 0x8A8A8A)], startPoint: .topLeading, endPoint: .bottomTrailing)
                        .overlay(Image(systemName: "heart.fill").font(.system(size: 22)).foregroundStyle(.white))
                        .frame(width: 56, height: 56)
                } else {
                    Artwork(url: item.artwork, radius: 0, pixels: 160).frame(width: 56, height: 56)
                }
                Text(item.title)
                    .mono(.titleSmall)
                    .foregroundStyle(Mono.text)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                    .padding(.horizontal, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(height: 56)
            .background(Mono.raised)
            .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
        }
        .buttonStyle(PressStyle(scale: 0.97))
    }
}

private struct Welcome: View {
    @Environment(Router.self) private var router

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Welcome to Monochrome").mono(.headlineSmall).foregroundStyle(Mono.text)
            Text("You haven't listened to anything yet. Search for your favorite songs to get started!")
                .mono(.bodyMedium)
                .foregroundStyle(Mono.muted)
                .padding(.top, 6)
            Button {
                router.select(.search)
                router.searchFocusToken += 1
            } label: {
                WelcomeSearchLabel()
            }
            .buttonStyle(.plain)
            .padding(.top, 18)
        }
        .padding(24)
        .background(LinearGradient(colors: [Color(hex: 0x1C1C1C), Color(hex: 0x0E0E0E)], startPoint: .topLeading, endPoint: .bottomTrailing), in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        .padding(16)
    }
}

private struct WelcomeSearchLabel: View {
    var body: some View {
        if #available(iOS 26, *), ThemeLook.glass {
            row(icon: Mono.text, text: Mono.muted)
                .glassEffect(.regular, in: .capsule)
        } else {
            row(icon: .black, text: Color(hex: 0x444444))
                .background(Mono.text, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
    }

    private func row(icon: Color, text: Color) -> some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass").font(.system(size: 17, weight: .semibold)).foregroundStyle(icon)
            Text("Artists, songs or albums").mono(.bodyLarge).foregroundStyle(text)
            Spacer()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 13)
        .contentShape(Rectangle())
    }
}
