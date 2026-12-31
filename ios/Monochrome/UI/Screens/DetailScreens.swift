import func MonochromeCore.smartSupported
import SwiftUI

enum Loadable<T: Sendable>: Sendable {
    case loading
    case failed(String)
    case ready(T)
}

struct ExtractedAccent: ViewModifier {
    let url: String?
    @Binding var accent: Color

    func body(content: Content) -> some View {
        content
            .environment(\.accent, accent)
            .task(id: url) {
                if let hit = AccentExtractor.cached(url) { accent = hit; return }
                let c = await AccentExtractor.accent(for: url)
                withAnimation(.easeOut(duration: 0.4)) { accent = c }
            }
    }
}

struct SoftCover: View {
    let url: String?
    @State private var image: UIImage?

    var body: some View {
        Color.clear
            .overlay {
                if let image {
                    Image(uiImage: image).resizable().interpolation(.high).aspectRatio(contentMode: .fill)
                        .transition(.opacity)
                }
            }
            .clipped()
            .task(id: url) {
                guard let url else { return }
                let img = await ImagePipeline.shared.image(url, pixels: 12)
                withAnimation(.easeOut(duration: 0.3)) { image = img }
            }
    }
}

struct DetailActions: View {
    let tracks: [Track]
    let from: String
    var leading: AnyView = AnyView(EmptyView())
    @Environment(PlayerEngine.self) private var player
    @Environment(\.accent) private var accent
    var tint: Color?

    var body: some View {
        let here = tracks.contains { $0.id == player.currentTrack?.id }
        HStack(spacing: 0) {
            leading
            Spacer()
            if !tracks.isEmpty {
                IconButton(icon: "shuffle", size: 22, color: Mono.muted, frame: 48) {
                    player.play(tracks, shuffle: true, from: from)
                }
                .padding(.trailing, 8)
                PlayCircle(playing: here && player.playWhenReady, color: tint ?? accent) {
                    if here { player.toggle() } else { player.play(tracks, from: from) }
                }
            }
        }
    }
}

@MainActor private func failure(_ title: String, retry: @escaping @MainActor () -> Void) -> some View {
    Pending { MessageState(icon: "wifi.exclamationmark", title: title, message: String(localized: "Check your connection and try again."), action: String(localized: "Retry"), onAction: retry) }
}

private struct Pending<Content: View>: View {
    @ViewBuilder let content: Content
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        content
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .overlay(alignment: .topLeading) {
                IconButton(icon: "chevron.backward", size: 18, frame: 44, glass: true) { dismiss() }
                    .padding(.leading, 4)
            }
    }
}

struct AlbumScreen: View {
    let id: String
    @Environment(AppModel.self) private var model
    @State private var state: Loadable<AlbumPage> = .loading
    @State private var attempt = 0

    var body: some View {
        Group {
            switch state {
            case .loading: Pending { LoadingState() }
            case .failed(let m): failure(m) { attempt += 1 }
            case .ready(let page): AlbumContent(page: page)
            }
        }
        .background(Mono.black)
        .hideNavBar()
        .task(id: attempt) {
            if case .ready = state { return }
            state = .loading
            if model.downloads.offline, let page = model.downloads.offlineAlbum(id) { state = .ready(page); return }
            do { state = .ready(try await model.data.album(id)) } catch { state = model.downloads.offlineAlbum(id).map { .ready($0) } ?? .failed(String(localized: "Couldn't load this album")) }
        }
    }
}

private struct AlbumContent: View {
    let page: AlbumPage
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @Environment(\.topInset) private var top
    @State private var accent: Color
    @State private var originalYear: String?

    init(page: AlbumPage) {
        self.page = page
        _accent = State(initialValue: AccentExtractor.cached(page.album.cover) ?? Mono.defaultAccent)
    }

    var body: some View {
        let album = page.album
        let saved = library.isSaved(album: album.id)
        let multiDisc = Set(page.tracks.compactMap(\.discNumber)).count > 1
        DetailScaffold(title: album.title, tint: accent, threshold: 520) {
            LazyVStack(alignment: .leading, spacing: 0) {
                AlbumHeader(page: page, accent: accent)
                DetailActions(tracks: page.tracks, from: album.title, leading: AnyView(HStack(spacing: 0) {
                    Button {
                        library.toggleAlbum(album)
                        let liked = !saved && UserDefaults.standard.bool(forKey: HomePrefs.likeAlbumTracks) ? library.likeAll(page.tracks) : 0
                        router.showToast(saved ? String(localized: "Removed from Library") : liked > 0 ? String(localized: "Saved to Library and liked \(liked) songs") : String(localized: "Saved to Library"))
                    } label: {
                        Image(systemName: saved ? "checkmark.circle.fill" : "plus.circle")
                            .font(.system(size: 26))
                            .foregroundStyle(saved ? accent : Mono.muted)
                            .contentTransition(.symbolEffect(.replace))
                            .frame(width: 48, height: 48)
                    }
                    .buttonStyle(PressStyle(scale: 0.85))
                    .accessibilityLabel(saved ? String(localized: "Remove album from Library") : String(localized: "Save album to Library"))
                    DownloadButton(tracks: page.tracks, size: 26, tint: accent)
                    RadioMixButtons(kind: .album, id: album.id, title: album.title, mix: album.artists.first { !$0.id.isEmpty }.map { MixIds.artist($0.id) })
                }))
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                ForEach(Array(page.tracks.enumerated()), id: \.element.id) { i, t in
                    if multiDisc, i == 0 || page.tracks[i - 1].discNumber != t.discNumber {
                        Text("Disc \(t.discNumber ?? 1)").mono(.labelMedium).foregroundStyle(Mono.muted)
                            .padding(.leading, 20).padding(.top, i == 0 ? 4 : 20).padding(.bottom, 6)
                    }
                    let same = t.artistLine == album.artistLine
                    TrackRow(track: t, lead: .number(t.trackNumber ?? i + 1), showArtist: !same, showDuration: same) {
                        player.play(page.tracks, start: i, from: album.title)
                    }
                }
                VStack(alignment: .leading, spacing: 4) {
                    if let d = album.releaseDate.flatMap(prettyDate) {
                        Text(d).mono(.bodyMedium).foregroundStyle(Mono.muted)
                    }
                    if let y = originalYear {
                        Text("Originally released \(y)").mono(.bodyMedium).foregroundStyle(Mono.muted)
                    }
                    if let c = page.copyright {
                        Text(c).mono(.bodySmall).foregroundStyle(Mono.faint)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 24)
                AlbumMoreSections(album: album, originalYear: $originalYear)
                Color.clear.frame(height: 24)
            }
        }
        .modifier(ExtractedAccent(url: album.cover, accent: $accent))
        .overlay(alignment: .topTrailing) { EntityMenuButton(target: .album(album)) }
        .trackSelectable("album:\(album.id)", page.tracks)
        .onAppear { library.recordRecent(.album, id: album.id, title: album.title, subtitle: album.artistLine, artwork: album.artwork) }
    }
}

private func prettyDate(_ s: String) -> String? {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.dateFormat = "yyyy-MM-dd"
    guard let d = f.date(from: String(s.prefix(10))) else { return nil }
    return d.formatted(.dateTime.day().month(.wide).year())
}

private struct AlbumHeader: View {
    let page: AlbumPage
    let accent: Color
    @Environment(\.topInset) private var top
    @Environment(Router.self) private var router

    var body: some View {
        let album = page.album
        VStack(spacing: 0) {
            GeometryReader { g in
                let side = g.size.width * 0.68
                Artwork(url: album.cover, radius: 8, pixels: 900)
                    .frame(width: side, height: side)
                    .themedShadow(color: accent.opacity(0.45), radius: 24, y: 8)
                    .pullGrow(rest: top + 64)
                    .frame(maxWidth: .infinity)
            }
            .aspectRatio(1 / 0.68, contentMode: .fit)
            .padding(.bottom, 24)
            Text(album.title).mono(.headlineMedium).foregroundStyle(Mono.text).multilineTextAlignment(.center).lineLimit(3)
            HStack(spacing: 0) {
                ForEach(Array(album.artists.enumerated()), id: \.offset) { i, a in
                    Button { if !a.id.isEmpty { router.open(.artist(a.id)) } } label: {
                        Text(a.name + (i < album.artists.count - 1 ? ", " : "")).mono(.titleMedium).foregroundStyle(accent)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.top, 6)
            Text([album.typeLabel, album.year, songCount(page.tracks.count), page.totalDurationMs > 0 ? formatTotalDuration(page.totalDurationMs) : nil].compactMap { $0 }.joined(separator: " · "))
                .mono(.bodyMedium).foregroundStyle(Mono.muted).padding(.top, 4)
        }
        .padding(.horizontal, 24)
        .padding(.top, top + 64)
        .padding(.bottom, 8)
        .frame(maxWidth: .infinity)
        .background {
            ZStack {
                SoftCover(url: album.cover).opacity(0.9)
                LinearGradient(colors: [accent.opacity(0.55), Mono.black.opacity(0.7), Mono.black], startPoint: .top, endPoint: .bottom)
            }.stretchy()
        }
    }
}

struct ArtistScreen: View {
    let id: String
    @Environment(AppModel.self) private var model
    @State private var state: Loadable<ArtistPage> = .loading
    @State private var attempt = 0

    var body: some View {
        Group {
            switch state {
            case .loading: Pending { LoadingState() }
            case .failed(let m): failure(m) { attempt += 1 }
            case .ready(let page): ArtistContent(page: page)
            }
        }
        .background(Mono.black)
        .hideNavBar()
        .task(id: attempt) {
            if case .ready = state { return }
            state = .loading
            do { state = .ready(try await model.data.artist(id)) } catch { state = .failed(String(localized: "Couldn't load this artist")) }
            for _ in 0..<3 {
                guard case .ready(let page) = state, page.partial else { return }
                do { try await Task.sleep(for: .seconds(4)) } catch { return }
                if let more = try? await model.data.artist(id) { state = .ready(more) }
            }
        }
    }
}

private struct ArtistContent: View {
    let page: ArtistPage
    @Environment(LibraryStore.self) private var library
    @State private var accent: Color

    init(page: ArtistPage) {
        self.page = page
        _accent = State(initialValue: AccentExtractor.cached(page.artist.avatar ?? page.banner) ?? Mono.defaultAccent)
    }

    var body: some View {
        let artist = page.artist
        let following = library.isFollowing(artist.id)
        DetailScaffold(title: artist.name, tint: accent, threshold: 320) {
            LazyVStack(alignment: .leading, spacing: 0) {
                ParallaxHero(url: page.banner ?? artist.avatar, name: artist.name)
                DetailActions(tracks: page.topTracks, from: artist.name, leading: AnyView(HStack(spacing: 4) {
                    PillButton(title: following ? String(localized: "Following") : String(localized: "Follow"), icon: following ? "checkmark" : nil) { library.toggleArtist(artist) }
                    RadioMixButtons(kind: .artist, id: artist.id, title: artist.name, mix: MixIds.artist(artist.id))
                }))
                .padding(.leading, 20)
                .padding(.trailing, 16)
                .padding(.top, 4)
                ArtistAbout(artist: artist)
                PopularTracks(page: page)
                InLibrarySection(artist: artist)
                AlbumSection(title: String(localized: "Albums"), albums: page.albums)
                AlbumSection(title: String(localized: "Singles & EPs"), albums: page.singles)
                AlbumSection(title: String(localized: "Compilations"), albums: page.compilations)
                UnreleasedArtistLink(name: artist.name)
                SimilarArtistsSection(artist: artist)
                if !page.albums.isEmpty || !page.singles.isEmpty { DiscographyButton(artist: artist) }
                Color.clear.frame(height: 24)
            }
        }
        .modifier(ExtractedAccent(url: artist.avatar ?? page.banner, accent: $accent))
        .overlay(alignment: .topTrailing) { EntityMenuButton(target: .artist(artist)) }
        .onAppear { library.recordRecent(.artist, id: artist.id, title: artist.name, subtitle: nil, artwork: artist.avatar) }
    }
}

private struct AlbumSection: View {
    let title: String
    let albums: [Album]

    var body: some View {
        if !albums.isEmpty {
            SectionHeader(title: title)
            HScroller {
                ForEach(albums) { AlbumCard(album: $0, showArtist: false, width: 150) }
            }
        }
    }
}

private struct ParallaxHero: View {
    let url: String?
    let name: String
    private let height: CGFloat = 380

    var body: some View {
        GeometryReader { g in
            let minY = g.frame(in: .named("detail")).minY
            let pull = max(minY, 0)
            let scrolled = max(-minY, 0)
            ZStack {
                Artwork(url: url, radius: 0, pixels: 1200)
                    .frame(width: g.size.width, height: height + pull)
                    .offset(y: scrolled * 0.45)
                LinearGradient(stops: [.init(color: .black.opacity(0.25), location: 0), .init(color: .clear, location: 0.55), .init(color: Mono.black, location: 1)], startPoint: .top, endPoint: .bottom)
            }
                .frame(width: g.size.width, height: height + pull)
                .clipped()
                .offset(y: -pull)
                .frame(width: g.size.width, height: height, alignment: .top)
                .overlay(alignment: .bottomLeading) {
                    Text(name).mono(.displayMedium).foregroundStyle(Mono.text).lineLimit(2)
                        .padding(.horizontal, 20).padding(.vertical, 12)
                }
        }
        .frame(height: height)
        .zIndex(1)
    }
}

struct CollectionScreen: View {
    let kind: CollectionKind
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerEngine.self) private var player
    @Environment(\.topInset) private var top

    var body: some View {
        let liked = kind == .liked
        let title = liked ? String(localized: "Liked Songs") : String(localized: "Recently played")
        let tracks = liked ? library.state.liked.map(\.value) : library.state.history.map(\.value)
        let tint = liked ? Color(white: 0.54) : Color(white: 0.29)
        DetailScaffold(title: title, tint: tint, threshold: 200) {
            CollectionBody(title: title, tracks: tracks, tint: tint, liked: liked)
        }
        .trackSelectable(liked ? "liked" : "history", tracks)
    }
}

private struct CollectionBody: View {
    let title: String
    let tracks: [Track]
    let tint: Color
    let liked: Bool
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerEngine.self) private var player
    @Environment(\.topInset) private var top

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: 6) {
                Text(title).mono(.displayMedium).foregroundStyle(Mono.text)
                Text(songCount(tracks.count)).mono(.bodyMedium).foregroundStyle(Mono.muted)
                if !tracks.isEmpty {
                    DetailActions(tracks: tracks, from: title, leading: AnyView(Group {
                        if !liked {
                            Button("Clear") { library.clearHistory() }.foregroundStyle(Mono.muted).font(ThemeLook.fixed(size: 15, weight: .medium))
                        }
                    }), tint: Mono.text)
                    .padding(.top, 6)
                }
            }
            .padding(.leading, 20)
            .padding(.trailing, 16)
            .padding(.top, top + 72)
            .padding(.bottom, 8)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(LinearGradient(colors: [tint.opacity(0.45), Mono.black], startPoint: .top, endPoint: .bottom).stretchy())
            if tracks.isEmpty {
                if liked {
                    MessageState(icon: "heart", title: String(localized: "Songs you like will appear here"), message: String(localized: "Tap the heart in the player to save a song."))
                } else {
                    MessageState(icon: "clock.arrow.circlepath", title: String(localized: "Nothing played yet"), message: String(localized: "Your listening history stays on this device."))
                }
            }
            ForEach(Array(tracks.enumerated()), id: \.offset) { i, t in
                TrackRow(track: t) { player.play(tracks, start: i, from: title) }
            }
            Color.clear.frame(height: 16)
        }
    }
}

private struct KeyedTrack: Identifiable, Equatable {
    let id: String
    let item: SavedTrack
}

private func keyed(_ tracks: [SavedTrack]) -> [KeyedTrack] {
    var seen: [String: Int] = [:]
    return tracks.map { s in
        seen[s.track.id, default: 0] += 1
        return KeyedTrack(id: "t:\(s.track.id)#\(seen[s.track.id]!)", item: s)
    }
}

struct PlaylistScreen: View {
    let id: String
    @Environment(AppModel.self) private var model
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @State private var remote: Loadable<UserPlaylist?> = .loading
    @State private var attempt = 0

    var body: some View {
        Group {
            if let own = library.playlist(id) {
                PlaylistContent(playlist: own, editable: true)
            } else {
                switch remote {
                case .loading: Pending { LoadingState() }
                case .failed(let m):
                    Pending { MessageState(icon: "wifi.exclamationmark", title: String(localized: "Couldn't load playlist"), message: m, action: String(localized: "Retry")) { attempt += 1 } }
                case .ready(nil):
                    Pending { MessageState(icon: "music.note.list", title: String(localized: "Playlist not found"), message: String(localized: "It may be private or deleted."), action: String(localized: "Go back")) { router.back() } }
                case .ready(let p?): PlaylistContent(playlist: p, editable: false)
                }
            }
        }
        .background(Mono.black)
        .hideNavBar()
        .task(id: attempt) {
            guard library.playlist(id) == nil else { return }
            remote = .loading
            do { remote = .ready(try await model.data.publicPlaylist(id)) } catch MonoError.notFound {
                remote = .ready(nil)
            } catch {
                remote = .failed(String(localized: "Check your connection and try again."))
            }
        }
    }
}

private enum Ask: Identifiable {
    case edit, rules, delete, share, login, people
    var id: Self { self }
}

private struct PlaylistContent: View {
    let playlist: UserPlaylist
    let editable: Bool
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @Environment(AccountStore.self) private var account
    @Environment(\.topInset) private var top
    @State private var accent: Color
    @State private var reorder = false
    @State private var ask: Ask?
    @State private var order: [KeyedTrack] = []
    @State private var listed: [Int]?
    @State private var dragging: String?
    @State private var dragOffset: CGFloat = 0
    @State private var moved = 0
    @State private var sharing = false
    @State private var checking = false
    @State private var missing: [ImportEntry] = []
    private let rowHeight: CGFloat = 56
    private var manual: Bool { editable && playlist.smart == nil }
    private var mine: Bool { playlist.shared?.owner ?? true }
    private var link: PlaylistLink? { manual && playlist.shared == nil ? playlist.link : nil }

    init(playlist: UserPlaylist, editable: Bool) {
        self.playlist = playlist
        self.editable = editable
        _accent = State(initialValue: AccentExtractor.cached(playlist.cover ?? playlist.images.first) ?? Mono.defaultAccent)
    }

    var body: some View {
        let tracks = playlist.tracks.map(\.track)
        DetailScaffold(title: playlist.name, tint: accent, threshold: 420) {
            LazyVStack(alignment: .leading, spacing: 0) {
                header(tracks)
                if tracks.isEmpty {
                    MessageState(icon: "music.note.list", title: editable && !manual ? String(localized: "No songs match yet") : String(localized: "This playlist is empty"), message: manual ? String(localized: "Long-press any song and choose Add to playlist.") : editable ? String(localized: "Songs from your library show up here once they fit the rules.") : nil)
                }
                if reorder && manual {
                    ForEach(order) { r in
                        EditRow(item: r.item, onRemove: {
                            guard let i = order.firstIndex(where: { $0.id == r.id }) else { return }
                            library.removeTrack(playlist.id, r.item.track.id, at: i)
                        }, handle: handle(r.id))
                        .frame(height: rowHeight)
                        .background(dragging == r.id ? Mono.elevated : .clear)
                        .offset(y: dragging == r.id ? dragOffset : 0)
                        .zIndex(dragging == r.id ? 1 : 0)
                    }
                } else {
                    PlaylistTracks(playlist: playlist, editable: manual, exportable: editable, order: $listed)
                }
                Color.clear.frame(height: 16)
            }
        }
        .modifier(ExtractedAccent(url: playlist.cover ?? playlist.images.first, accent: $accent))
        .trackSelectable("playlist:\(playlist.id)", listed?.filter { $0 < tracks.count }.map { tracks[$0] } ?? tracks)
        .onAppear {
            order = keyed(playlist.tracks)
            library.recordRecent(.playlist, id: playlist.id, title: playlist.name, subtitle: nil, artwork: playlist.cover ?? playlist.images.first)
        }
        .task(id: playlist.smart != nil) { if editable, playlist.smart != nil { await library.refreshSmart(playlist.id) } }
        .task(id: link?.url) { if link != nil { check(manual: false) } }
        .sheet(isPresented: Binding(get: { !missing.isEmpty }, set: { if !$0 { missing = [] } })) {
            MissingSongsSheet(name: playlist.name, entries: missing)
        }
        .onChange(of: playlist.tracks) { _, t in if dragging == nil { order = keyed(t) } }
        .sheet(isPresented: Binding(get: { ask == .edit }, set: { if !$0 { ask = nil } })) {
            PlaylistEditor(initial: playlist) { name, description, cover, isPublic in
                library.updatePlaylist(playlist.id, name: name, description: description, cover: cover, isPublic: isPublic)
                ask = nil
            }
        }
        .sheet(isPresented: Binding(get: { ask == .rules }, set: { if !$0 { ask = nil } })) {
            SmartPlaylistEditor(initial: playlist) { name, rules in
                ask = nil
                Task { await library.editSmart(playlist.id, name: name, rules: rules) }
            }
        }
        .sheet(isPresented: Binding(get: { ask == .people }, set: { if !$0, ask == .people { ask = nil } })) {
            CollaborateSheet(playlist: playlist, onLeave: remove)
        }
        .alert(alertTitle, isPresented: Binding(get: { ask != nil && ask != .edit && ask != .rules && ask != .people }, set: { if !$0 { ask = nil } }), presenting: ask) { a in
            Button("Cancel", role: .cancel) {}
            switch a {
            case .delete:
                Button(mine ? String(localized: "Delete") : String(localized: "Leave", comment: "Confirmation dialog button. Short."), role: .destructive, action: remove)
            case .share:
                Button("Make public") {
                    library.setPublic(playlist.id, true)
                    sharing = true
                }
            case .login:
                Button("Sign in") { router.open(.login) }
            case .edit, .rules, .people: EmptyView()
            }
        } message: { a in
            switch a {
            case .delete:
                if playlist.shared == nil { Text("\"\(playlist.name)\" will be removed from all your devices.") }
                else if mine { Text("\"\(playlist.name)\" will be deleted for everyone in it.") }
                else { Text("\"\(playlist.name)\" disappears from your library. Songs you added stay for the others.") }
            case .share: Text("Only public playlists can be opened from a link. Anyone with the link will be able to view it.")
            case .login: Text("Playlists are shared from your Monochrome account. Sign in so the link works for others.")
            case .edit, .rules, .people: EmptyView()
            }
        }
        .sheet(isPresented: $sharing) {
            ShareSheet(items: ["\(playlist.name)\nhttps://monochrome.st/userplaylist/\(playlist.id)"])
                .presentationDetents([.medium, .large])
        }
    }

    private func check(manual: Bool) {
        guard !checking else { return }
        checking = manual
        Task {
            do {
                let r = try await library.checkLink(playlist.id, manual: manual)
                if r.added > 0 {
                    router.showToast(String(localized: "New songs added: \(r.added.formatted())"))
                } else if manual, r.missing.isEmpty {
                    router.showToast(String(localized: "No new songs"))
                }
                if manual { missing = r.missing }
            } catch {
                if manual { router.showToast(error.localizedDescription) }
            }
            if manual { checking = false }
        }
    }

    private func remove() {
        let toast = mine ? String(localized: "Playlist deleted") : String(localized: "You left the playlist", comment: "Toast after leaving a shared playlist.")
        library.deletePlaylist(playlist.id)
        router.showToast(toast)
        router.back()
    }

    private var alertTitle: String {
        switch ask {
        case .delete: mine ? String(localized: "Delete playlist?") : String(localized: "Leave playlist?", comment: "Confirmation dialog title for leaving a shared playlist.")
        case .share: String(localized: "Make playlist public?")
        case .login: String(localized: "Sign in to share")
        default: ""
        }
    }

    @ViewBuilder private func header(_ tracks: [Track]) -> some View {
        let pinned = library.isPinned(playlist.id)
        VStack(alignment: .leading, spacing: 0) {
            PlaylistCover(playlist: playlist, radius: 6)
                .frame(width: 200, height: 200)
                .themedShadow(color: .black.opacity(0.4), radius: 16, y: 6)
                .frame(maxWidth: .infinity)
                .padding(.bottom, 20)
            Text(playlist.name).mono(.headlineLarge).foregroundStyle(Mono.text)
            if let d = playlist.description, !d.trimmingCharacters(in: .whitespaces).isEmpty {
                Text(d).mono(.bodyMedium).foregroundStyle(Mono.muted).padding(.top, 6)
            }
            HStack(spacing: 5) {
                if editable {
                    Image(systemName: playlist.shared != nil ? "person.2.fill" : playlist.isPublic ? "globe" : "lock.fill").font(.system(size: 12)).foregroundStyle(Mono.muted)
                }
                Text([
                    playlist.shared == nil ? nil : String(localized: "Shared playlist", comment: "Playlist subtitle: a playlist several people edit together."),
                    playlist.shared.map { peopleCount($0.members.count) },
                    editable && (playlist.shared == nil || playlist.isPublic) ? (playlist.isPublic ? String(localized: "Public") : String(localized: "Private")) : nil,
                    songCount(tracks.count), playlist.durationMs > 0 ? formatTotalDuration(playlist.durationMs) : nil,
                    link.map { String(localized: "From \($0.serviceName)") }].compactMap { $0 }.joined(separator: " · "))
                    .mono(.bodyMedium).foregroundStyle(Mono.muted)
            }
            .padding(.top, 8)
            HStack(spacing: 0) {
                if editable {
                    IconButton(icon: pinned ? "pin.fill" : "pin", size: 19, color: pinned ? Mono.text : Mono.muted) { library.togglePin(playlist.id) }
                    if manual {
                        IconButton(icon: playlist.shared == nil ? "person.badge.plus" : "person.2", size: 19, color: Mono.muted) { ask = .people }
                            .accessibilityLabel(playlist.shared == nil ? String(localized: "Collaborate", comment: "Button on your own playlist: turn it into a playlist other people can edit too. Short verb.") : String(localized: "People", comment: "Button on a shared playlist: opens the member list."))
                    }
                    if let smart = playlist.smart, smartSupported(rules: smart) {
                        IconButton(icon: "slider.horizontal.3", size: 19, color: Mono.muted) { ask = .rules }
                            .accessibilityLabel("Edit rules")
                    }
                    if manual, tracks.count > 1 {
                        IconButton(icon: "arrow.up.arrow.down", size: 19, color: reorder ? Mono.text : Mono.muted) {
                            order = keyed(playlist.tracks)
                            withAnimation(.spring(ratio: 0.9, stiffness: 400)) { reorder.toggle() }
                        }
                        .accessibilityLabel(reorder ? String(localized: "Done") : String(localized: "Reorder", comment: "Button on a playlist: change the order of its songs. Short verb."))
                    }
                    IconButton(icon: "square.and.arrow.up", size: 19, color: Mono.muted) {
                        if account.user == nil { ask = .login } else if !playlist.isPublic { ask = playlist.shared == nil ? .share : .people } else { sharing = true }
                    }
                    DownloadButton(tracks: tracks, size: 21, frame: 44, tint: accent)
                    Menu {
                        if mine { Button { ask = .edit } label: { Label("Edit playlist", systemImage: "pencil") } }
                        if link != nil {
                            Button { check(manual: true) } label: { Label("Check for new songs", systemImage: "arrow.clockwise") }.disabled(checking)
                            Button {
                                library.stopLink(playlist.id)
                                router.showToast(String(localized: "New songs won't be added anymore"))
                            } label: { Label("Stop adding new songs", systemImage: "xmark.circle") }
                        }
                        Button(role: .destructive) { ask = .delete } label: {
                            if mine { Label("Delete", systemImage: "trash") } else { Label("Leave playlist", systemImage: "rectangle.portrait.and.arrow.right") }
                        }
                    } label: {
                        Image(systemName: "ellipsis").font(.system(size: 19)).foregroundStyle(Mono.muted).frame(width: 44, height: 44).contentShape(Rectangle())
                    }
                    .accessibilityLabel("More options")
                } else {
                    let saved = library.isSaved(ref: playlist.id)
                    Button {
                        library.setSaved(ItemRef(kind: .playlist, id: playlist.id, title: playlist.name, subtitle: songCount(tracks.count), artwork: playlist.cover ?? playlist.images.first, count: tracks.count), saved: !saved)
                        router.showToast(saved ? String(localized: "Removed from Library") : String(localized: "Saved to Library"))
                    } label: {
                        Image(systemName: saved ? "checkmark.circle.fill" : "plus.circle")
                            .font(.system(size: 22))
                            .foregroundStyle(saved ? accent : Mono.muted)
                            .contentTransition(.symbolEffect(.replace))
                            .frame(width: 44, height: 44)
                    }
                    .buttonStyle(PressStyle(scale: 0.85))
                    .accessibilityLabel(saved ? String(localized: "Remove from Library") : String(localized: "Save to Library"))
                    DownloadButton(tracks: tracks, size: 21, frame: 44, tint: accent)
                    IconButton(icon: "plus.square.on.square", size: 19, color: Mono.muted) {
                        let copy = library.createPlaylist(name: playlist.name, tracks: tracks, description: playlist.description ?? "", cover: playlist.cover)
                        router.showToast(String(localized: "Saved to your playlists"))
                        router.open(.playlist(copy.id))
                    }
                    IconButton(icon: "square.and.arrow.up", size: 19, color: Mono.muted) { sharing = true }
                    if !tracks.isEmpty { RadioMixButtons(kind: .playlist, title: playlist.name, tracks: tracks) }
                }
                Spacer()
                if reorder {
                    Button("Done") { withAnimation(.spring(ratio: 0.9, stiffness: 400)) { reorder = false } }
                        .font(ThemeLook.fixed(size: 15, weight: .semibold)).foregroundStyle(Mono.text).padding(.horizontal, 12)
                } else if !tracks.isEmpty {
                    IconButton(icon: "shuffle", size: 22, color: Mono.muted, frame: 48) { player.play(tracks, shuffle: true, from: playlist.name) }
                        .padding(.trailing, 8)
                    PlayCircle(playing: false, color: Mono.text) { player.play(tracks, from: playlist.name) }
                }
            }
            .padding(.top, 8)
            .padding(.leading, -12)
        }
        .padding(.leading, 20)
        .padding(.trailing, 16)
        .padding(.top, top + 64)
        .padding(.bottom, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(LinearGradient(colors: [accent.opacity(0.45), Mono.black], startPoint: .top, endPoint: .bottom).stretchy())
    }

    private func handle(_ key: String) -> some Gesture {
        DragGesture(minimumDistance: 0, coordinateSpace: .named("detail"))
            .onChanged { v in
                if dragging == nil {
                    dragging = key
                    moved = 0
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                }
                guard var i = order.firstIndex(where: { $0.id == key }) else { return }
                var off = v.translation.height - CGFloat(moved) * rowHeight
                var swaps: [(Int, Int)] = []
                while off > rowHeight / 2, i < order.count - 1 { swaps.append((i, i + 1)); i += 1; moved += 1; off -= rowHeight }
                while off < -rowHeight / 2, i > 0 { swaps.append((i, i - 1)); i -= 1; moved -= 1; off += rowHeight }
                if swaps.isEmpty {
                    dragOffset = off
                } else {
                    UISelectionFeedbackGenerator().selectionChanged()
                    withAnimation(.spring(ratio: 0.9, stiffness: 600)) {
                        for (a, b) in swaps { order.swapAt(a, b) }
                    }
                    var t = Transaction()
                    t.disablesAnimations = true
                    withTransaction(t) { dragOffset = off }
                }
            }
            .onEnded { _ in
                withAnimation(.spring(ratio: 0.9, stiffness: 600)) { dragOffset = 0 }
                dragging = nil
                commit()
            }
    }

    private func commit() {
        library.setOrder(playlist.id, order.map(\.item))
    }
}

private struct EditRow<G: Gesture>: View {
    let item: SavedTrack
    let onRemove: () -> Void
    let handle: G

    var body: some View {
        let t = item.track
        HStack(spacing: 0) {
            IconButton(icon: "xmark", size: 16, color: Mono.muted, action: onRemove)
            Artwork(url: t.cover, radius: 4, pixels: 132).frame(width: 44, height: 44).padding(.trailing, 12)
            VStack(alignment: .leading, spacing: 2) {
                Text(t.title).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                Text(t.artistLine).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Image(systemName: "line.3.horizontal")
                .font(.system(size: 17))
                .foregroundStyle(Mono.muted)
                .frame(width: 48, height: 48)
                .contentShape(Rectangle())
                .gesture(handle)
        }
        .padding(.horizontal, 4)
    }
}

struct ShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ vc: UIActivityViewController, context: Context) {}
}
