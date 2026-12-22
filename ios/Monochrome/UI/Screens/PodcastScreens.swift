import SwiftUI

private enum PodcastSearchState {
    case idle, loading, failed, ready(PodcastResults)
}

struct PodcastsScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var genres: [PodcastGenre] = []
    @State private var genre: Int?
    @State private var top: Loadable<[PodcastShow]> = .loading
    @State private var topAttempt = 0
    @State private var query = ""
    @State private var search: PodcastSearchState = .idle
    @State private var searchAttempt = 0
    @FocusState private var focused: Bool

    private var trimmed: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 4) {
                    IconButton(icon: "chevron.backward", size: 18, frame: 44, glass: true) { dismiss() }
                    Text("Podcasts").mono(.titleLarge).foregroundStyle(Mono.text).lineLimit(1)
                    Spacer()
                }
                .padding(.horizontal, 4)
                .padding(.vertical, 4)
                field
                    .padding(.horizontal, 16)
                    .padding(.vertical, 4)
                switch search {
                case .idle: browse
                case .loading: LoadingState().padding(.top, 40)
                case .failed:
                    MessageState(icon: "wifi.exclamationmark", title: String(localized: "Podcast search is unavailable"), message: String(localized: "Check your connection and try again."), action: String(localized: "Retry")) { searchAttempt += 1 }
                case .ready(let r): results(r)
                }
                Color.clear.frame(height: 24)
            }
        }
        .scrollIndicators(.hidden)
        .scrollDismissesKeyboard(.immediately)
        .background(Mono.black)
        .hideNavBar()
        .task {
            guard genres.isEmpty, let api = model.podcasts else { return }
            if let g = try? await api.podcastGenres() { genres = g }
        }
        .task(id: "\(genre ?? -1)|\(topAttempt)") {
            guard let api = model.podcasts else { top = .failed(""); return }
            top = .loading
            do {
                let shows = try await api.topPodcasts(genre: genre)
                guard !Task.isCancelled else { return }
                top = .ready(unique(shows))
            } catch {
                guard !Task.isCancelled else { return }
                top = .failed("")
            }
        }
        .task(id: "\(trimmed)|\(searchAttempt)") {
            let q = trimmed
            guard !q.isEmpty else { search = .idle; return }
            try? await Task.sleep(for: .milliseconds(320))
            guard !Task.isCancelled, let api = model.podcasts else { return }
            if case .ready = search {} else { search = .loading }
            do {
                let r = try await api.searchPodcasts(q)
                guard !Task.isCancelled else { return }
                search = .ready(PodcastResults(shows: unique(r.shows), episodes: unique(r.episodes)))
            } catch {
                guard !Task.isCancelled else { return }
                search = .failed
            }
        }
    }

    private var field: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass").font(.system(size: 17, weight: .semibold)).foregroundStyle(Mono.muted)
            TextField("", text: $query, prompt: Text("Search podcasts and episodes").foregroundStyle(Mono.faint))
                .font(.system(size: 16))
                .foregroundStyle(Mono.text)
                .tint(Mono.text)
                .focused($focused)
                .submitLabel(.search)
                .autocorrectionDisabled()
                .onSubmit { focused = false }
            if !query.isEmpty {
                IconButton(icon: "xmark", size: 15, color: Mono.muted, frame: 40) {
                    query = ""
                    focused = true
                }
                .accessibilityLabel(String(localized: "Clear"))
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, 4)
        .frame(height: 50)
        .glassField()
    }

    @ViewBuilder private var browse: some View {
        if !genres.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    Chip(text: String(localized: "All"), selected: genre == nil) { genre = nil }
                    ForEach(genres) { g in
                        Chip(text: g.name, selected: genre == g.id) { genre = g.id }
                    }
                }
                .padding(.horizontal, 16)
            }
            .scrollClipDisabled()
            .padding(.top, 12)
        }
        SectionHeader(title: String(localized: "Top shows"))
        switch top {
        case .loading:
            LoadingState()
        case .failed:
            MessageState(icon: "wifi.exclamationmark", title: String(localized: "Couldn't load podcasts"), message: String(localized: "Check your connection and try again."), action: String(localized: "Retry")) { topAttempt += 1 }
        case .ready(let shows):
            if shows.isEmpty {
                MessageState(icon: "mic", title: String(localized: "No shows here yet"))
            } else {
                LazyVGrid(columns: [GridItem(.flexible(), spacing: 14, alignment: .top), GridItem(.flexible(), alignment: .top)], spacing: 18) {
                    ForEach(shows) { s in
                        Button { open(s) } label: { PodcastCard(show: s) }
                            .buttonStyle(PressStyle())
                    }
                }
                .padding(.horizontal, 16)
            }
        }
    }

    @ViewBuilder private func results(_ r: PodcastResults) -> some View {
        if r.isEmpty {
            MessageState(icon: "magnifyingglass", title: String(localized: "No podcasts found for “\(trimmed)”"))
        } else {
            if !r.shows.isEmpty {
                SectionHeader(title: String(localized: "Shows"))
                ForEach(r.shows) { s in
                    ListRow(artwork: s.cover, title: s.title, subtitle: s.author ?? String(localized: "Podcast"), explicit: s.explicit) { open(s) }
                }
            }
            if !r.episodes.isEmpty {
                SectionHeader(title: String(localized: "Episodes"))
                ForEach(Array(r.episodes.enumerated()), id: \.element.id) { i, e in
                    EpisodeRow(episode: e, showShow: true) {
                        focused = false
                        model.player.play(r.episodes.map(\.track), start: i, from: e.showTitle ?? String(localized: "Podcasts"))
                    }
                }
            }
        }
    }

    private func open(_ show: PodcastShow) {
        focused = false
        router.open(.podcast(show.id))
    }
}

private func unique<T: Identifiable>(_ items: [T]) -> [T] {
    var seen = Set<T.ID>()
    return items.filter { seen.insert($0.id).inserted }
}

private struct PodcastCard: View {
    let show: PodcastShow

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Color.clear
                .aspectRatio(1, contentMode: .fit)
                .overlay { Artwork(url: show.cover, radius: 6, pixels: 480) }
            Text(show.title)
                .mono(.titleSmall)
                .foregroundStyle(Mono.text)
                .lineLimit(2)
                .multilineTextAlignment(.leading)
                .padding(.top, 10)
            if let author = show.author {
                Text(author)
                    .mono(.bodySmall)
                    .foregroundStyle(Mono.muted)
                    .lineLimit(1)
                    .padding(.top, 2)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
    }
}

struct EpisodeRow: View {
    let episode: PodcastEpisode
    var showShow = false
    let onTap: () -> Void
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @Environment(\.accent) private var accent

    var body: some View {
        let current = player.currentTrack?.id == episode.track.id
        HStack(spacing: 0) {
            Artwork(url: CoverStore.shared.display(episode.image, track: episode.track.id, album: episode.track.albumId), radius: 4, pixels: 168).frame(width: 56, height: 56).padding(.trailing, 14)
            VStack(alignment: .leading, spacing: 3) {
                Text(episode.title)
                    .mono(.titleSmall)
                    .foregroundStyle(current ? accent : Mono.text)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                HStack(spacing: 0) {
                    if current {
                        EqualizerBars(playing: player.isPlaying, color: accent, size: 12).padding(.trailing, 6)
                    }
                    if episode.explicit { ExplicitBadge() }
                    Text(meta).mono(.bodySmall).foregroundStyle(Mono.muted).lineLimit(1)
                }
                if let d = episode.description {
                    Text(d).mono(.bodySmall).foregroundStyle(Mono.faint).lineLimit(2).multilineTextAlignment(.leading)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Spacer(minLength: 8)
            IconButton(icon: "ellipsis", size: 17, color: Mono.muted) { openMenu() }
                .accessibilityLabel(String(localized: "More options"))
        }
        .padding(.leading, 20)
        .padding(.trailing, 4)
        .padding(.vertical, 9)
        .contentShape(Rectangle())
        .onTapGesture(perform: onTap)
        .onLongPressGesture(minimumDuration: 0.4) {
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            openMenu()
        }
    }

    private var meta: String {
        [
            showShow ? episode.showTitle : nil,
            episode.published?.formatted(date: .abbreviated, time: .omitted),
            episode.durationMs > 0 ? formatTotalDuration(episode.durationMs) : nil,
        ].compactMap { $0 }.joined(separator: " · ")
    }

    private func openMenu() {
        MenuStore.shared.slot = nil
        router.trackMenu = episode.track
    }
}

struct PodcastsEntry: View {
    @Environment(Router.self) private var router

    var body: some View {
        Button { router.open(.podcasts) } label: {
            HStack(spacing: 14) {
                Image(systemName: "mic.fill")
                    .font(.system(size: 19, weight: .semibold))
                    .foregroundStyle(Mono.text)
                    .frame(width: 44, height: 44)
                    .background(Mono.elevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text("Podcasts").mono(.titleMedium).foregroundStyle(Mono.text)
                    Text("Top shows, genres and episodes").mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "chevron.forward")
                    .flipsForRightToLeftLayoutDirection(true)
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(Mono.muted)
            }
            .padding(16)
            .background(Mono.raised, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(PressStyle(scale: 0.98))
    }
}

struct PodcastShowScreen: View {
    let id: String
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var state: Loadable<PodcastPage> = .loading
    @State private var attempt = 0
    @State private var oldest = false
    @State private var loadingMore = false

    var body: some View {
        Group {
            switch state {
            case .loading:
                LoadingState()
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .overlay(alignment: .topLeading) { back }
            case .failed(let m):
                MessageState(icon: "wifi.exclamationmark", title: m, message: String(localized: "Check your connection and try again."), action: String(localized: "Retry")) { attempt += 1 }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .overlay(alignment: .topLeading) { back }
            case .ready(let page):
                PodcastShowContent(page: page, oldest: oldest, loadingMore: loadingMore, toggleSort: { oldest.toggle() }, loadMore: loadMore)
            }
        }
        .background(Mono.black)
        .hideNavBar()
        .task(id: "\(attempt)|\(oldest)") {
            if case .ready(let p) = state, p.oldest == oldest { return }
            loadingMore = false
            if case .ready = state {} else { state = .loading }
            guard let api = model.podcasts else { state = .failed(String(localized: "Couldn't load this podcast")); return }
            do {
                let page = try await api.podcastShow(id, offset: 0, oldest: oldest)
                guard !Task.isCancelled else { return }
                state = .ready(PodcastPage(page: page, oldest: oldest))
            } catch {
                guard !Task.isCancelled else { return }
                state = .failed(String(localized: "Couldn't load this podcast"))
            }
        }
    }

    private var back: some View {
        IconButton(icon: "chevron.backward", size: 18, frame: 44, glass: true) { dismiss() }
            .padding(.leading, 4)
    }

    private func loadMore() {
        guard case .ready(let p) = state, !loadingMore, p.episodes.count < p.total, let api = model.podcasts else { return }
        loadingMore = true
        let sort = p.oldest
        Task {
            defer { loadingMore = false }
            guard let next = try? await api.podcastShow(id, offset: p.episodes.count, oldest: sort),
                  case .ready(var cur) = state, cur.oldest == sort else { return }
            let seen = Set(cur.episodes.map(\.id))
            let added = next.episodes.filter { !seen.contains($0.id) }
            cur.episodes += added
            cur.total = added.isEmpty ? cur.episodes.count : next.total
            state = .ready(cur)
        }
    }
}

private struct PodcastPage: Sendable {
    var show: PodcastShow
    var episodes: [PodcastEpisode]
    var total: Int
    var oldest: Bool

    init(page: PodcastShowPage, oldest: Bool) {
        show = page.show
        episodes = unique(page.episodes)
        total = page.total
        self.oldest = oldest
    }
}

private struct PodcastShowContent: View {
    let page: PodcastPage
    let oldest: Bool
    let loadingMore: Bool
    let toggleSort: () -> Void
    let loadMore: () -> Void
    @Environment(PlayerEngine.self) private var player
    @State private var accent: Color
    @State private var expanded = false

    init(page: PodcastPage, oldest: Bool, loadingMore: Bool, toggleSort: @escaping () -> Void, loadMore: @escaping () -> Void) {
        self.page = page
        self.oldest = oldest
        self.loadingMore = loadingMore
        self.toggleSort = toggleSort
        self.loadMore = loadMore
        _accent = State(initialValue: AccentExtractor.cached(page.show.cover) ?? Mono.defaultAccent)
    }

    var body: some View {
        let show = page.show
        let tracks = page.episodes.map(\.track)
        let first = page.episodes.first
        let playingFirst = first.map { player.currentTrack?.id == $0.track.id } ?? false
        DetailScaffold(title: show.title, tint: accent, threshold: 520) {
            LazyVStack(alignment: .leading, spacing: 0) {
                PodcastHeader(page: page, accent: accent)
                HStack(spacing: 0) {
                    if show.explicit { ExplicitBadge().padding(.leading, 4) }
                    Button(action: toggleSort) {
                        HStack(spacing: 6) {
                            Image(systemName: "arrow.up.arrow.down").font(.system(size: 13, weight: .semibold))
                            Text(oldest ? String(localized: "Oldest first") : String(localized: "Newest first")).mono(.labelLarge)
                        }
                        .foregroundStyle(Mono.muted)
                        .frame(height: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressStyle())
                    .accessibilityLabel(String(localized: "Sort"))
                    .accessibilityValue(oldest ? String(localized: "Oldest first") : String(localized: "Newest first"))
                    Spacer()
                    if first != nil {
                        Text(oldest ? String(localized: "Play first") : String(localized: "Play latest"))
                            .mono(.labelLarge)
                            .foregroundStyle(Mono.muted)
                            .padding(.trailing, 12)
                            .accessibilityHidden(true)
                        PlayCircle(playing: playingFirst && player.playWhenReady, color: accent) {
                            if playingFirst { player.toggle() } else { player.play(tracks, from: show.title) }
                        }
                        .accessibilityLabel(oldest ? String(localized: "Play first") : String(localized: "Play latest"))
                    }
                }
                .padding(.leading, 16)
                .padding(.trailing, 16)
                .padding(.vertical, 8)
                if let d = show.description, !d.isEmpty {
                    Text(d)
                        .mono(.bodyMedium)
                        .foregroundStyle(Mono.muted)
                        .lineLimit(expanded ? nil : 4)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 20)
                        .padding(.vertical, 8)
                        .contentShape(Rectangle())
                        .onTapGesture { withAnimation(.easeOut(duration: 0.2)) { expanded.toggle() } }
                }
                ForEach(Array(page.episodes.enumerated()), id: \.element.id) { i, e in
                    EpisodeRow(episode: e) { player.play(tracks, start: i, from: show.title) }
                }
                if page.episodes.count < page.total {
                    Button(action: loadMore) {
                        HStack(spacing: 8) {
                            if loadingMore { ProgressView().controlSize(.small).tint(Mono.muted) }
                            Text("Load more episodes").mono(.labelLarge)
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
                Color.clear.frame(height: 24)
            }
        }
        .modifier(ExtractedAccent(url: show.cover, accent: $accent))
        .overlay(alignment: .topTrailing) { PodcastMenuButton(show: show) }
    }
}

private struct PodcastHeader: View {
    let page: PodcastPage
    let accent: Color
    @Environment(\.topInset) private var top

    var body: some View {
        let show = page.show
        VStack(spacing: 0) {
            GeometryReader { g in
                let side = g.size.width * 0.6
                Artwork(url: show.cover, radius: 8, pixels: 900)
                    .frame(width: side, height: side)
                    .themedShadow(color: accent.opacity(0.45), radius: 24, y: 8)
                    .pullGrow(rest: top + 64)
                    .frame(maxWidth: .infinity)
            }
            .aspectRatio(1 / 0.6, contentMode: .fit)
            .padding(.bottom, 24)
            Text(show.title).mono(.headlineMedium).foregroundStyle(Mono.text).multilineTextAlignment(.center).lineLimit(3)
            if let author = show.author {
                Text(author).mono(.titleMedium).foregroundStyle(accent).multilineTextAlignment(.center).lineLimit(2).padding(.top, 6)
            }
            let meta = [show.categories.first, page.total > 0 ? episodeCount(page.total) : nil].compactMap { $0 }.joined(separator: " · ")
            if !meta.isEmpty {
                Text(meta).mono(.bodyMedium).foregroundStyle(Mono.muted).multilineTextAlignment(.center).padding(.top, 4)
            }
        }
        .padding(.horizontal, 24)
        .padding(.top, top + 64)
        .padding(.bottom, 8)
        .frame(maxWidth: .infinity)
        .background {
            ZStack {
                SoftCover(url: show.cover).opacity(0.9)
                LinearGradient(colors: [accent.opacity(0.55), Mono.black.opacity(0.7), Mono.black], startPoint: .top, endPoint: .bottom)
            }.stretchy()
        }
    }
}

private func episodeCount(_ n: Int) -> String {
    String(localized: "\(n) episodes", comment: "Number of episodes in a podcast show. Short.")
}
