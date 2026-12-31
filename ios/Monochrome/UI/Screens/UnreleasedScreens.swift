import SwiftUI

private let columns = [GridItem(.flexible(), spacing: 14, alignment: .top), GridItem(.flexible(), alignment: .top)]

struct UnreleasedScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var state: Loadable<[UnreleasedArtist]> = .loading
    @State private var attempt = 0
    @State private var query = ""

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 4) {
                    IconButton(icon: "chevron.backward", size: 18, frame: 44, glass: true) { dismiss() }
                    Text("Unreleased Music").mono(.titleLarge).foregroundStyle(Mono.text).lineLimit(1)
                    Spacer()
                }
                .padding(4)
                SearchField(query: $query, prompt: String(localized: "Search artists"))
                    .padding(.horizontal, 16)
                    .padding(.vertical, 4)
                Button { if let url = URL(string: "https://artistgrid.cx") { openURL(url) } } label: {
                    Text("Unreleased songs and info provided by ArtistGrid. Consider donating to them.")
                        .mono(.bodySmall)
                        .foregroundStyle(Mono.muted)
                        .multilineTextAlignment(.leading)
                }
                .buttonStyle(PressStyle())
                .padding(.horizontal, 20)
                .padding(.vertical, 12)
                switch state {
                case .loading: LoadingState().padding(.top, 40)
                case .failed: LoadFailed { attempt += 1 }
                case .ready(let all): grid(all)
                }
                Color.clear.frame(height: 24)
            }
        }
        .scrollIndicators(.hidden)
        .scrollDismissesKeyboard(.immediately)
        .background(Mono.black)
        .hideNavBar()
        .task(id: attempt) {
            if case .ready = state { return }
            state = .loading
            do {
                guard let api = model.unreleased else { state = .failed(""); return }
                let artists = try await api.unreleasedArtists()
                guard !Task.isCancelled else { return }
                state = .ready(artists)
            } catch {
                guard !Task.isCancelled else { return }
                state = .failed("")
            }
        }
    }

    @ViewBuilder private func grid(_ all: [UnreleasedArtist]) -> some View {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let shown = q.isEmpty ? all : all.filter { $0.name.localizedStandardContains(q) }
        if shown.isEmpty {
            MessageState(icon: "magnifyingglass", title: String(localized: "No artists found matching your search."))
        } else {
            LazyVGrid(columns: columns, spacing: 18) {
                ForEach(shown) { a in
                    Button { router.open(.unreleasedArtist(a.id)) } label: {
                        VStack(spacing: 10) {
                            Color.clear
                                .aspectRatio(1, contentMode: .fit)
                                .overlay { Artwork(url: a.image, circle: true, pixels: 480) }
                                .clipShape(Circle())
                            Text(a.name).mono(.titleSmall).foregroundStyle(Mono.text).lineLimit(2).multilineTextAlignment(.center)
                        }
                        .frame(maxWidth: .infinity)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressStyle())
                }
            }
            .padding(.horizontal, 16)
        }
    }
}

private struct SearchField: View {
    @Binding var query: String
    let prompt: String
    @FocusState private var focused: Bool

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass").font(.system(size: 17, weight: .semibold)).foregroundStyle(Mono.muted)
            TextField("", text: $query, prompt: Text(prompt).foregroundStyle(Mono.faint))
                .font(ThemeLook.fixed(size: 16))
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
}

private struct LoadFailed: View {
    let retry: () -> Void

    var body: some View {
        MessageState(icon: "wifi.exclamationmark", title: String(localized: "Could not load unreleased music"), message: String(localized: "Check your connection and try again."), action: String(localized: "Retry"), onAction: retry)
    }
}

private struct BackOverlay: ViewModifier {
    @Environment(\.dismiss) private var dismiss

    func body(content: Content) -> some View {
        content
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .overlay(alignment: .topLeading) {
                IconButton(icon: "chevron.backward", size: 18, frame: 44, glass: true) { dismiss() }
                    .padding(.leading, 4)
            }
    }
}

private struct EraGrid: View {
    let artist: UnreleasedArtist
    let eras: [UnreleasedEra]
    @Environment(Router.self) private var router

    var body: some View {
        LazyVGrid(columns: columns, spacing: 18) {
            ForEach(eras) { e in
                Button { router.open(.unreleasedProject(artist.id, e.name)) } label: {
                    VStack(alignment: .leading, spacing: 0) {
                        Color.clear
                            .aspectRatio(1, contentMode: .fit)
                            .overlay { Artwork(url: e.artwork(artist.id), radius: 6, pixels: 480, fallback: artist.image) }
                            .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                        Text(e.name).mono(.titleSmall).foregroundStyle(Mono.text).lineLimit(2).multilineTextAlignment(.leading).padding(.top, 10)
                        Text(availableCount(e.availableCount)).mono(.bodySmall).foregroundStyle(Mono.muted).lineLimit(1).padding(.top, 2)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressStyle())
            }
        }
        .padding(.horizontal, 16)
    }
}

private func availableCount(_ n: Int) -> String { String(localized: "\(n) available") }

@MainActor private func play(_ track: Track, in tracks: [Track], from: String, player: PlayerEngine, router: Router) {
    guard track.playable else {
        router.showToast(String(localized: "Stream unavailable"))
        return
    }
    let queue = tracks.filter(\.playable)
    player.play(queue, start: queue.firstIndex { $0.id == track.id } ?? 0, from: from)
}

struct UnreleasedArtistScreen: View {
    let sheetId: String
    @Environment(AppModel.self) private var model
    @State private var state: Loadable<UnreleasedArtistPage> = .loading
    @State private var attempt = 0

    var body: some View {
        Group {
            switch state {
            case .loading: LoadingState().modifier(BackOverlay())
            case .failed: LoadFailed { attempt += 1 }.modifier(BackOverlay())
            case .ready(let page): UnreleasedArtistContent(page: page)
            }
        }
        .background(Mono.black)
        .hideNavBar()
        .task(id: attempt) {
            if case .ready = state { return }
            state = .loading
            do {
                guard let api = model.unreleased else { state = .failed(""); return }
                let page = try await api.unreleasedArtist(sheetId)
                guard !Task.isCancelled else { return }
                state = .ready(page)
            } catch {
                guard !Task.isCancelled else { return }
                state = .failed("")
            }
        }
    }
}

private struct UnreleasedArtistContent: View {
    let page: UnreleasedArtistPage
    @Environment(AppModel.self) private var model
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @Environment(\.topInset) private var top
    @State private var accent: Color
    @State private var query = ""
    @State private var results: Loadable<[Track]>?
    @State private var searchAttempt = 0

    init(page: UnreleasedArtistPage) {
        self.page = page
        _accent = State(initialValue: AccentExtractor.cached(page.artist.image) ?? Mono.defaultAccent)
    }

    private var trimmed: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    private var found: [Track] { if case .ready(let tracks)? = results { tracks } else { [] } }

    var body: some View {
        let artist = page.artist
        DetailScaffold(title: artist.name, tint: accent, threshold: 420) {
            LazyVStack(alignment: .leading, spacing: 0) {
                header
                SearchField(query: $query, prompt: String(localized: "Search all unreleased songs"))
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                switch results {
                case nil:
                    SectionHeader(title: String(localized: "Projects"))
                    EraGrid(artist: artist, eras: page.eras)
                case .loading: LoadingState().padding(.top, 40)
                case .failed: LoadFailed { searchAttempt += 1 }
                case .ready(let tracks):
                    if tracks.isEmpty {
                        MessageState(icon: "magnifyingglass", title: String(localized: "No songs found."))
                    } else {
                        ForEach(tracks) { t in
                            TrackRow(track: t) { play(t, in: tracks, from: artist.name, player: player, router: router) }
                        }
                    }
                }
                Color.clear.frame(height: 24)
            }
        }
        .scrollDismissesKeyboard(.immediately)
        .modifier(ExtractedAccent(url: artist.image, accent: $accent))
        .trackSelectable("unreleased:\(artist.id)", found)
        .task(id: "\(trimmed)|\(searchAttempt)") {
            let q = trimmed
            guard !q.isEmpty else { results = nil; return }
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled, let api = model.unreleased else { return }
            if case .ready = results {} else { results = .loading }
            do {
                let tracks = try await api.searchUnreleased(artist.id, query: q)
                guard !Task.isCancelled else { return }
                results = .ready(tracks)
            } catch {
                guard !Task.isCancelled else { return }
                results = .failed("")
            }
        }
    }

    private var header: some View {
        VStack(spacing: 0) {
            GeometryReader { g in
                let side = g.size.width * 0.5
                Artwork(url: page.artist.image, circle: true, pixels: 700)
                    .frame(width: side, height: side)
                    .pullGrow(rest: top + 64)
                    .frame(maxWidth: .infinity)
            }
            .aspectRatio(1 / 0.5, contentMode: .fit)
            .padding(.bottom, 20)
            Text(page.artist.name).mono(.headlineMedium).foregroundStyle(Mono.text).multilineTextAlignment(.center).lineLimit(3)
            Text(String(localized: "\(page.eras.count) unreleased projects")).mono(.bodyMedium).foregroundStyle(Mono.muted).padding(.top, 4)
            if page.eras.contains(where: { $0.availableCount > 0 }) {
                Button(action: shuffle) {
                    HStack(spacing: 8) {
                        Image(systemName: "shuffle").font(.system(size: 15, weight: .semibold))
                        Text("Shuffle").mono(.labelLarge)
                    }
                    .foregroundStyle(Mono.black)
                    .padding(.horizontal, 22)
                    .frame(height: 44)
                    .background(Mono.text, in: Capsule())
                }
                .buttonStyle(PressStyle())
                .padding(.top, 16)
            }
        }
        .padding(.horizontal, 24)
        .padding(.top, top + 64)
        .padding(.bottom, 12)
        .frame(maxWidth: .infinity)
        .background {
            ZStack {
                SoftCover(url: page.artist.image).opacity(0.9)
                LinearGradient(colors: [accent.opacity(0.55), Mono.black.opacity(0.7), Mono.black], startPoint: .top, endPoint: .bottom)
            }.stretchy()
        }
    }

    private func shuffle() {
        let artist = page.artist
        Task {
            let tracks = (try? await model.unreleased?.shuffleUnreleased(artist.id)) ?? []
            if tracks.isEmpty {
                router.showToast(String(localized: "Could not load unreleased music"))
            } else {
                player.play(tracks, from: artist.name)
            }
        }
    }
}

struct UnreleasedProjectScreen: View {
    let sheetId: String
    let era: String
    @Environment(AppModel.self) private var model
    @State private var state: Loadable<UnreleasedProject> = .loading
    @State private var attempt = 0

    var body: some View {
        Group {
            switch state {
            case .loading: LoadingState().modifier(BackOverlay())
            case .failed: LoadFailed { attempt += 1 }.modifier(BackOverlay())
            case .ready(let page): UnreleasedProjectContent(page: page)
            }
        }
        .background(Mono.black)
        .hideNavBar()
        .task(id: attempt) {
            if case .ready = state { return }
            state = .loading
            do {
                guard let api = model.unreleased else { state = .failed(""); return }
                let page = try await api.unreleasedProject(sheetId, era: era)
                guard !Task.isCancelled else { return }
                state = .ready(page)
            } catch {
                guard !Task.isCancelled else { return }
                state = .failed("")
            }
        }
    }
}

private struct UnreleasedProjectContent: View {
    let page: UnreleasedProject
    let cover: String?
    let queue: [Track]
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @Environment(\.topInset) private var top
    @State private var accent: Color
    @State private var expanded = false

    init(page: UnreleasedProject) {
        self.page = page
        cover = page.era.artwork(page.artist.id)
        queue = page.tracks.filter(\.playable)
        _accent = State(initialValue: AccentExtractor.cached(cover) ?? Mono.defaultAccent)
    }

    var body: some View {
        let artist = page.artist
        let era = page.era
        DetailScaffold(title: era.name, tint: accent, threshold: 520) {
            LazyVStack(alignment: .leading, spacing: 0) {
                header
                if !queue.isEmpty {
                    DetailActions(tracks: queue, from: era.name, leading: AnyView(HStack(spacing: 0) {
                        IconButton(icon: "plus.circle", size: 24, color: Mono.muted, frame: 48) { router.addToPlaylist = queue }
                            .accessibilityLabel(String(localized: "Add to playlist"))
                        DownloadButton(tracks: queue, size: 26, tint: accent)
                    }))
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                }
                if let d = era.description, !d.isEmpty {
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
                if page.tracks.isEmpty {
                    MessageState(icon: "music.note", title: String(localized: "No tracks in this project."))
                }
                ForEach(Array(page.tracks.enumerated()), id: \.element.id) { i, t in
                    let same = t.artistLine == artist.name
                    TrackRow(track: t, lead: .number(i + 1), showArtist: !same, showDuration: same && t.durationMs > 0) {
                        play(t, in: page.tracks, from: era.name, player: player, router: router)
                    }
                }
                if !page.others.isEmpty {
                    SectionHeader(title: String(localized: "More unreleased from \(artist.name)"))
                    EraGrid(artist: artist, eras: page.others)
                }
                Color.clear.frame(height: 24)
            }
        }
        .modifier(ExtractedAccent(url: cover, accent: $accent))
        .trackSelectable("unreleased:\(artist.id)/\(era.name)", page.tracks)
    }

    private var header: some View {
        VStack(spacing: 0) {
            GeometryReader { g in
                let side = g.size.width * 0.68
                Artwork(url: cover, radius: 8, pixels: 900, fallback: page.artist.image)
                    .frame(width: side, height: side)
                    .pullGrow(rest: top + 64)
                    .frame(maxWidth: .infinity)
            }
            .aspectRatio(1 / 0.68, contentMode: .fit)
            .padding(.bottom, 24)
            Text(page.era.name).mono(.headlineMedium).foregroundStyle(Mono.text).multilineTextAlignment(.center).lineLimit(3)
            Button { router.open(.unreleasedArtist(page.artist.id)) } label: {
                Text(page.artist.name).mono(.titleMedium).foregroundStyle(accent)
            }
            .buttonStyle(.plain)
            .padding(.top, 6)
            if let t = page.era.timeline, !t.isEmpty {
                Text(t).mono(.bodyMedium).foregroundStyle(Mono.muted).multilineTextAlignment(.center).padding(.top, 4)
            }
            Text([songCount(page.tracks.count), availableCount(queue.count)].joined(separator: " · "))
                .mono(.bodyMedium).foregroundStyle(Mono.muted).padding(.top, 4)
        }
        .padding(.horizontal, 24)
        .padding(.top, top + 64)
        .padding(.bottom, 8)
        .frame(maxWidth: .infinity)
        .background {
            ZStack {
                SoftCover(url: cover).opacity(0.9)
                LinearGradient(colors: [accent.opacity(0.55), Mono.black.opacity(0.7), Mono.black], startPoint: .top, endPoint: .bottom)
            }.stretchy()
        }
    }
}

struct UnreleasedArtistLink: View {
    let name: String
    @Environment(AppModel.self) private var model
    @Environment(Router.self) private var router
    @State private var match: UnreleasedArtist?

    var body: some View {
        VStack(spacing: 0) {
            if let match {
                Button { router.open(.unreleasedArtist(match.id)) } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "waveform").font(.system(size: 15, weight: .semibold))
                        Text("Unreleased Music").mono(.labelLarge)
                    }
                    .foregroundStyle(Mono.text)
                    .padding(.horizontal, 18)
                    .frame(height: 40)
                    .background(Mono.elevated, in: Capsule())
                }
                .buttonStyle(PressStyle())
                .padding(.horizontal, 20)
                .padding(.top, 28)
            }
        }
        .task(id: name) { match = try? await model.unreleased?.findUnreleasedArtist(name) }
    }
}
