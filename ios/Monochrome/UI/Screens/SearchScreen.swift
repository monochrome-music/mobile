import SwiftUI

private enum SearchFilter: String, CaseIterable {
    case all = "All", songs = "Songs", albums = "Albums", artists = "Artists", playlists = "Playlists"

    var title: String {
        switch self {
        case .all: String(localized: "All")
        case .songs: String(localized: "Songs")
        case .albums: String(localized: "Albums")
        case .artists: String(localized: "Artists")
        case .playlists: String(localized: "Playlists")
        }
    }
}

private enum SearchState {
    case idle, loading, failed(String), ready(SearchResults)
}

struct SearchScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @State private var query = ""
    @State private var filter: SearchFilter = .all
    @State private var state: SearchState = .idle
    @State private var attempt = 0
    @State private var playlists: [CatalogPlaylist] = []
    @FocusState private var focused: Bool
    @Environment(PlayerEngine.self) private var player

    private var trimmed: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: 0) {
                Text("Search").mono(.headlineLarge).foregroundStyle(Mono.text)
                    .padding(.leading, 4)
                    .padding(.bottom, 14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                    .onTapGesture { focused = false }
                field
                if !trimmed.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(SearchFilter.allCases, id: \.self) { f in
                                Chip(text: f.title, selected: filter == f) { filter = f }
                            }
                        }
                    }
                    .padding(.top, 12)
                    .scrollClipDisabled()
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 16)
            content
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .contentShape(Rectangle())
                .simultaneousGesture(TapGesture().onEnded { focused = false })
        }
        .background(Mono.black)
        .hideNavBar()
        .task(id: "\(trimmed)|\(attempt)") {
            let q = trimmed
            guard !q.isEmpty else {
                state = .idle
                return
            }
            guard SearchLink(q) == nil else { return }
            try? await Task.sleep(for: .milliseconds(320))
            guard !Task.isCancelled else { return }
            if case .ready = state {} else { state = .loading }
            do {
                if let pages = model.pages {
                    let (r, p) = try await pages.searchFull(q)
                    guard !Task.isCancelled else { return }
                    playlists = p
                    state = .ready(r)
                } else {
                    let r = try await model.data.search(q)
                    guard !Task.isCancelled else { return }
                    playlists = []
                    state = .ready(r)
                }
            } catch {
                guard !Task.isCancelled else { return }
                state = .failed(String(localized: "Search is unavailable right now"))
            }
        }
        .onChange(of: query) { _, q in
            guard let link = SearchLink(q.trimmingCharacters(in: .whitespacesAndNewlines)) else { return }
            query = ""
            focused = false
            open(link)
        }
        .onChange(of: router.searchFocusToken) { _, _ in focused = true }
        .onChange(of: query) { old, q in if q.count > old.count + 1, router.openLink(q) { query = "" } }
        .onChange(of: router.tab) { _, t in
            if t == .search { if query.isEmpty { focused = true } } else { focused = false }
        }
    }

    private func open(_ link: SearchLink) {
        switch link {
        case .album(let id): router.open(.album(id))
        case .artist(let id): router.open(.artist(id))
        case .playlist(let id): router.open(.playlist(id))
        case .catalogPlaylist: router.showToast(String(localized: "This playlist can't be opened in the app"))
        case .track(let id):
            guard let pages = model.pages else { return }
            Task {
                do { player.play([try await pages.track(id)], from: String(localized: "Search")) } catch { router.showToast(String(localized: "Couldn't open this track")) }
            }
        }
    }

    private var field: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass").font(.system(size: 17, weight: .semibold)).foregroundStyle(Mono.muted)
            TextField("", text: $query, prompt: Text("Artists, songs or albums").foregroundStyle(Mono.faint))
                .font(ThemeLook.fixed(size: 16))
                .foregroundStyle(Mono.text)
                .tint(Mono.text)
                .focused($focused)
                .submitLabel(.search)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .onSubmit {
                    library.recordSearch(query)
                    focused = false
                }
            if !query.isEmpty {
                IconButton(icon: "xmark", size: 15, color: Mono.muted, frame: 40) {
                    query = ""
                    focused = true
                }
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, 4)
        .frame(height: 50)
        .glassField()
    }

    @ViewBuilder private var content: some View {
        switch state {
        case .idle:
            VStack(spacing: 0) {
                BrowseEntry(icon: "mic.fill", title: String(localized: "Podcasts"), subtitle: String(localized: "Top shows, genres and episodes"), route: .podcasts).padding(.horizontal, 16).padding(.top, 16)
                BrowseEntry(icon: "waveform", title: String(localized: "Unreleased Music"), subtitle: "ArtistGrid", route: .unreleased).padding(.horizontal, 16).padding(.top, 12)
                RecentSearches(pick: { query = $0 })
            }
        case .loading:
            LoadingState().frame(maxHeight: .infinity, alignment: .top).padding(.top, 40)
        case let .failed(message):
            MessageState(icon: "wifi.exclamationmark", title: message, message: String(localized: "Check your connection and try again."), action: String(localized: "Retry")) { attempt += 1 }
                .frame(maxHeight: .infinity)
        case let .ready(r):
            if r.isEmpty && playlists.isEmpty {
                MessageState(icon: "magnifyingglass", title: String(localized: "No results for “\(trimmed)”"), message: String(localized: "Try a different spelling or fewer words."))
                    .frame(maxHeight: .infinity)
            } else {
                SearchResultsList(query: trimmed, results: r, playlists: playlists, filter: filter) { library.recordSearch(query) }
            }
        }
    }
}

private struct RecentSearches: View {
    let pick: (String) -> Void
    @Environment(LibraryStore.self) private var library

    var body: some View {
        let searches = library.state.searches
        if searches.isEmpty {
            MessageState(icon: "magnifyingglass", title: String(localized: "Find your music"), message: String(localized: "Search millions of songs in lossless quality."))
                .frame(maxHeight: .infinity)
        } else {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    HStack {
                        Text("Recent searches").mono(.titleMedium).foregroundStyle(Mono.text)
                        Spacer()
                        Button("Clear") { withAnimation { library.clearSearches() } }
                            .font(ThemeLook.fixed(size: 14, weight: .semibold))
                            .foregroundStyle(Mono.muted)
                            .frame(height: 40)
                            .padding(.horizontal, 12)
                    }
                    .padding(.leading, 20)
                    .padding(.trailing, 8)
                    .padding(.top, 16)
                    ForEach(searches, id: \.self) { s in
                        HStack(spacing: 16) {
                            Image(systemName: "clock.arrow.circlepath").font(.system(size: 17)).foregroundStyle(Mono.faint)
                            Text(s).mono(.bodyLarge).foregroundStyle(Mono.text).lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                            IconButton(icon: "xmark", size: 14, color: Mono.faint, frame: 44) { withAnimation { library.removeSearch(s) } }
                        }
                        .padding(.leading, 20)
                        .padding(.trailing, 4)
                        .contentShape(Rectangle())
                        .onTapGesture { pick(s) }
                    }
                }
            }
            .scrollDismissesKeyboard(.immediately)
        }
    }
}

private struct SearchResultsList: View {
    let query: String
    let results: SearchResults
    let playlists: [CatalogPlaylist]
    let filter: SearchFilter
    let commit: () -> Void
    @Environment(AppModel.self) private var model
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @State private var tracks: [Track]?
    @State private var albums: [Album]?
    @State private var artists: [Artist]?
    @State private var exhausted: Set<SearchFilter> = []
    @State private var loadingMore = false

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                switch filter {
                case .all:
                    if let top = results.top { TopResultCard(top: top, commit: commit) }
                    if !results.tracks.isEmpty {
                        SectionHeader(title: String(localized: "Songs"))
                        ForEach(Array(results.tracks.prefix(5).enumerated()), id: \.element.id) { i, t in
                            TrackRow(track: t) { commit(); player.play(results.tracks, start: i, from: String(localized: "Search")) }
                        }
                    }
                    if !results.artists.isEmpty {
                        SectionHeader(title: String(localized: "Artists"))
                        HScroller {
                            ForEach(results.artists) { a in ArtistCard(artist: a, width: 110).simultaneousGesture(TapGesture().onEnded(commit)) }
                        }
                    }
                    if !results.albums.isEmpty {
                        SectionHeader(title: String(localized: "Albums"))
                        HScroller {
                            ForEach(results.albums) { a in AlbumCard(album: a).simultaneousGesture(TapGesture().onEnded(commit)) }
                        }
                    }
                    if !playlists.isEmpty {
                        SectionHeader(title: String(localized: "Playlists"))
                        HScroller {
                            ForEach(playlists) { p in
                                Button { openPlaylist() } label: { MediaCard(artwork: p.artwork, title: p.title, subtitle: playlistLine(p)) }
                                    .buttonStyle(PressStyle())
                            }
                        }
                    }
                case .songs:
                    let list = tracks ?? results.tracks
                    ForEach(Array(list.enumerated()), id: \.element.id) { i, t in
                        TrackRow(track: t) { commit(); player.play(list, start: i, from: String(localized: "Search")) }
                    }
                    more(.songs, count: list.count)
                case .albums:
                    ForEach(albums ?? results.albums) { a in
                        ListRow(artwork: a.cover, title: a.title, subtitle: [a.typeLabel, a.artistLine, a.year].compactMap { $0 }.joined(separator: " · "), explicit: a.explicit) {
                            commit(); router.open(.album(a.id))
                        }
                    }
                    more(.albums, count: (albums ?? results.albums).count)
                case .artists:
                    ForEach(artists ?? results.artists) { a in
                        ListRow(artwork: a.avatar, title: a.name, subtitle: String(localized: "Artist"), circle: true) { commit(); router.open(.artist(a.id)) }
                    }
                    more(.artists, count: (artists ?? results.artists).count)
                case .playlists:
                    if playlists.isEmpty {
                        Text("No playlists found.").mono(.bodyMedium).foregroundStyle(Mono.muted).padding(20)
                    }
                    ForEach(playlists) { p in
                        ListRow(artwork: p.artwork, title: p.title, subtitle: playlistLine(p)) { openPlaylist() }
                    }
                }
                Color.clear.frame(height: 16)
            }
            .padding(.top, 4)
        }
        .scrollDismissesKeyboard(.immediately)
        .trackSelectable("search", filter == .all ? Array(results.tracks.prefix(5)) : tracks ?? results.tracks)
        .onChange(of: query) {
            tracks = nil
            albums = nil
            artists = nil
            exhausted = []
        }
    }

    private func playlistLine(_ p: CatalogPlaylist) -> String {
        [String(localized: "Playlist"), p.trackCount.map { songCount($0) }].compactMap { $0 }.joined(separator: " · ")
    }

    private func openPlaylist() {
        commit()
        router.showToast(String(localized: "This playlist can't be opened in the app"))
    }

    @ViewBuilder private func more(_ f: SearchFilter, count: Int) -> some View {
        if count > 0 && !exhausted.contains(f) && model.pages != nil {
            Button { loadMore(f, count: count) } label: {
                HStack(spacing: 8) {
                    if loadingMore { ProgressView().controlSize(.small).tint(Mono.muted) }
                    Text("Load more").mono(.labelLarge)
                }
                .foregroundStyle(Mono.text)
                .padding(.horizontal, 18)
                .frame(height: 40)
                .background(Mono.elevated, in: Capsule())
            }
            .buttonStyle(PressStyle())
            .disabled(loadingMore)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
        }
    }

    private func loadMore(_ f: SearchFilter, count: Int) {
        guard let pages = model.pages else { return }
        let limit = count + 20
        loadingMore = true
        Task {
            defer { loadingMore = false }
            var got = 0
            switch f {
            case .songs:
                if let r = try? await pages.searchTracks(query, limit: limit), r.count > count { tracks = r; got = r.count }
            case .albums:
                if let r = try? await pages.searchAlbums(query, limit: limit), r.count > count { albums = r; got = r.count }
            case .artists:
                if let r = try? await pages.searchArtists(query, limit: limit), r.count > count { artists = r; got = r.count }
            default: break
            }
            if got < limit { exhausted.insert(f) }
        }
    }
}

private enum SearchLink {
    case album(String), artist(String), track(String), playlist(String), catalogPlaylist(String)

    init?(_ text: String) {
        guard !text.contains(" "), let url = URL(string: text.hasPrefix("http") ? text : "https://" + text), let rawHost = url.host?.lowercased() else { return nil }
        let host = rawHost.hasPrefix("www.") ? String(rawHost.dropFirst(4)) : rawHost
        guard ["monochrome.st", "monochrome.tf", "samidy.com"].contains(host) else { return nil }
        var parts = url.pathComponents.filter { $0 != "/" }
        if parts.isEmpty, let f = url.fragment { parts = f.split(separator: "/").map(String.init) }
        guard parts.count >= 2 else { return nil }
        let kind = parts[0].lowercased()
        var rest = Array(parts.dropFirst())
        while rest.count > 1, ["t", "tracks", "mono", "monochrome"].contains(rest[0].lowercased()) { rest.removeFirst() }
        guard let id = rest.first?.removingPercentEncoding?.nilIfEmpty else { return nil }
        switch kind {
        case "album": self = .album(id)
        case "artist": self = .artist(id)
        case "track", "song": self = .track(id)
        case "userplaylist": self = .playlist(id)
        case "playlist": self = .catalogPlaylist(id)
        default: return nil
        }
    }
}

struct ListRow: View {
    let artwork: String?
    let title: String
    let subtitle: String
    var circle = false
    var explicit = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Artwork(url: artwork, radius: 4, circle: circle, pixels: 160).frame(width: 56, height: 56)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                    HStack(spacing: 6) {
                        if explicit { ExplicitBadge() }
                        Text(subtitle).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 8)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle(scale: 0.98))
    }
}

private struct TopResultCard: View {
    let top: TopResult
    let commit: () -> Void
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router

    var body: some View {
        let (art, title, sub, circle, isTrack): (String?, String, String, Bool, Bool) = switch top {
        case let .artist(a): (a.avatar, a.name, String(localized: "Artist"), true, false)
        case let .album(a): (a.cover, a.title, [a.typeLabel, a.artistLine].joined(separator: " · "), false, false)
        case let .track(t): (t.cover, t.title, [String(localized: "Song"), t.artistLine].joined(separator: " · "), false, true)
        }
        VStack(alignment: .leading, spacing: 0) {
            Text("Top result").mono(.titleLarge).foregroundStyle(Mono.text).padding(.leading, 4).padding(.bottom, 12)
            Button {
                commit()
                switch top {
                case let .artist(a): router.open(.artist(a.id))
                case let .album(a): router.open(.album(a.id))
                case let .track(t): player.play([t], from: String(localized: "Search"))
                }
            } label: {
                HStack(spacing: 16) {
                    Artwork(url: art, radius: 6, circle: circle, pixels: 320).frame(width: 88, height: 88)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(title).mono(.headlineSmall).foregroundStyle(Mono.text).lineLimit(2).multilineTextAlignment(.leading)
                        Text(sub).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Image(systemName: isTrack ? "play.fill" : "arrow.up.right")
                        .flipsForRightToLeftLayoutDirection(!isTrack)
                        .font(.system(size: 17, weight: .bold))
                        .foregroundStyle(Mono.onText)
                        .frame(width: 44, height: 44)
                        .background(Mono.text, in: Circle())
                }
                .padding(16)
                .background(Mono.raised, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
            .buttonStyle(PressStyle(scale: 0.98))
        }
        .padding(.horizontal, 16)
        .padding(.top, 20)
    }
}
