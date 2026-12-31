import SwiftUI

struct PlaylistTracks: View {
    let playlist: UserPlaylist
    let editable: Bool
    var exportable = false
    @Environment(AppModel.self) private var model
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @State private var sort: PlaylistSort = .custom
    @State private var query = ""
    @Binding var order: [Int]?
    @State private var loaded = false
    @State private var suggestions: [Track] = []
    @State private var loading = false
    @State private var refresh = 0

    var body: some View {
        let saved = playlist.tracks
        let idx = (order ?? Array(saved.indices)).filter { $0 < saved.count }
        let tracks = idx.map { saved[$0].track }
        controls(saved.isEmpty)
        ForEach(Array(idx.enumerated()), id: \.element) { pos, i in
            if editable {
                HStack(spacing: 0) {
                    TrackRow(track: saved[i].track) { player.play(tracks, start: pos, from: playlist.name) }
                    .environment(\.playlistSlot, editable ? PlaylistSlot(id: playlist.id, index: i) : nil)
                    AddedBy(playlist: playlist, trackId: saved[i].track.id)
                    IconButton(icon: "minus.circle", size: 18, color: Mono.muted, frame: 40) { remove(i) }
                        .accessibilityLabel("Remove from playlist")
                        .padding(.trailing, 6)
                }
            } else {
                TrackRow(track: saved[i].track) { player.play(tracks, start: pos, from: playlist.name) }
                    .environment(\.playlistSlot, editable ? PlaylistSlot(id: playlist.id, index: i) : nil)
            }
        }
        if idx.isEmpty && !saved.isEmpty {
            Text("No matching songs").mono(.bodyMedium).foregroundStyle(Mono.muted).frame(maxWidth: .infinity).padding(.vertical, 32)
        }
        if editable && !saved.isEmpty {
            suggestionsSection
        }
    }

    @ViewBuilder private func controls(_ empty: Bool) -> some View {
        Group {
            if empty {
                Color.clear.frame(height: 1)
            } else {
                HStack(spacing: 8) {
                    HStack(spacing: 8) {
                        Image(systemName: "magnifyingglass").font(.system(size: 14, weight: .semibold)).foregroundStyle(Mono.muted)
                        TextField("", text: $query, prompt: Text("Search in playlist").foregroundStyle(Mono.faint))
                            .font(ThemeLook.fixed(size: 15))
                            .foregroundStyle(Mono.text)
                            .tint(Mono.text)
                            .autocorrectionDisabled()
                            .textInputAutocapitalization(.never)
                            .submitLabel(.search)
                        if !query.isEmpty {
                            Button { query = "" } label: {
                                Image(systemName: "xmark.circle.fill").font(.system(size: 15)).foregroundStyle(Mono.faint)
                            }
                            .accessibilityLabel("Clear search")
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 9)
                    .glassField()
                    Menu {
                        Picker("Sort", selection: $sort) {
                            ForEach(PlaylistSort.all, id: \.self) { Text($0.label).tag($0) }
                        }
                    } label: {
                        Image(systemName: "line.3.horizontal.decrease")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundStyle(sort == .custom ? Mono.muted : Mono.text)
                            .frame(width: 38, height: 38)
                            .glassCircleToggle(selected: sort != .custom)
                    }
                    .accessibilityLabel("Sort: \(sort.label)")
                    if exportable { PlaylistExportButton(playlist: playlist) }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 8)
            }
        }
        .onAppear {
            guard !loaded else { return }
            loaded = true
            sort = model.data.playlistIO?.sort(playlist.id) ?? .custom
            recompute()
        }
        .onChange(of: sort) { _, s in
            model.data.playlistIO?.setSort(playlist.id, s)
            recompute()
        }
        .onChange(of: query) { recompute() }
        .onChange(of: playlist.tracks) { recompute() }
    }

    private var suggestionsSection: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .center) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Recommended Songs").mono(.titleLarge).foregroundStyle(Mono.text)
                    Text("Suggested Songs From Your Playlist").mono(.bodySmall).foregroundStyle(Mono.muted)
                }
                Spacer()
                IconButton(icon: "arrow.clockwise", size: 17, color: Mono.muted, frame: 40) { refresh += 1 }
                    .accessibilityLabel("Refresh Recommendations")
                    .disabled(loading)
            }
            .padding(.leading, 20)
            .padding(.trailing, 8)
            .padding(.top, 28)
            .padding(.bottom, 8)
            if suggestions.isEmpty {
                Group {
                    if loading {
                        ProgressView().tint(Mono.muted)
                    } else {
                        Text("No suggestions right now").mono(.bodyMedium).foregroundStyle(Mono.muted)
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 24)
            }
            ForEach(Array(suggestions.enumerated()), id: \.element.id) { i, t in
                HStack(spacing: 0) {
                    TrackRow(track: t) { player.play(suggestions, start: i, from: playlist.name) }
                    IconButton(icon: "plus.circle", size: 20, color: Mono.muted, frame: 40) { add(t) }
                        .accessibilityLabel("Add to this playlist")
                        .padding(.trailing, 6)
                }
            }
        }
        .task(id: refresh) { await loadSuggestions() }
    }

    private func recompute() {
        let q = query.trimmingCharacters(in: .whitespaces)
        order = sort == .custom && q.isEmpty ? nil : PlaylistIO.order(playlist.tracks, sort: sort, query: q)
    }

    private func remove(_ index: Int) {
        guard index < playlist.tracks.count else { return }
        library.removeTrack(playlist.id, playlist.tracks[index].track.id, at: index)
        router.showToast(String(localized: "Removed from playlist"))
    }

    private func add(_ track: Track) {
        let added = library.addTracks(playlist.id, [track])
        withAnimation { suggestions.removeAll { $0.id == track.id } }
        router.showToast(added > 0 ? String(localized: "Added \"\(track.title)\" to playlist") : String(localized: "Already in playlist"))
    }

    private func loadSuggestions() async {
        loading = true
        if refresh > 0 { suggestions = [] }
        let seeds = playlist.tracks.map(\.track)
        let exclude = Set(seeds.map(\.id))
        let found = await model.data.similar(to: Array(seeds.shuffled().prefix(10)), excluding: exclude, limit: 20)
        guard !Task.isCancelled else { return }
        suggestions = found.filter { !exclude.contains($0.id) }
        loading = false
    }
}

struct PlaylistExportButton: View {
    let playlist: UserPlaylist
    @Environment(AppModel.self) private var model
    @Environment(Router.self) private var router
    @State private var file: URL?
    @State private var busy = false

    var body: some View {
        Menu {
            Button { export(json: false) } label: { Label("Export as CSV", systemImage: "tablecells") }
            Button { export(json: true) } label: { Label("Export as JSON", systemImage: "curlybraces") }
        } label: {
            Image(systemName: "square.and.arrow.down.on.square")
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(Mono.muted)
                .frame(width: 38, height: 38)
        }
        .disabled(busy)
        .accessibilityLabel("Export playlist")
        .sheet(item: Binding(get: { file.map(ExportedFile.init) }, set: { file = $0?.url })) { f in
            ShareSheet(items: [f.url]).presentationDetents([.medium, .large])
        }
    }

    private func export(json: Bool) {
        guard let io = model.data.playlistIO else { return }
        busy = true
        if playlist.tracks.contains(where: { $0.track.albumId != nil }) { router.showToast(String(localized: "Fetching track details for export…")) }
        let p = playlist
        Task {
            defer { busy = false }
            do {
                let content = try await io.export(p, json: json)
                let url = FileManager.default.temporaryDirectory.appending(path: PlaylistIO.fileName(p.name, ext: json ? "json" : "csv"))
                try content.write(to: url, atomically: true, encoding: .utf8)
                file = url
            } catch {
                router.showToast(String(localized: "Failed to export playlist."))
            }
        }
    }
}
