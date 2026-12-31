import SwiftUI

struct LibraryScreen: View {
    @Environment(Router.self) private var router
    @Environment(DownloadStore.self) private var downloads
    @Environment(\.accent) private var accent
    @State private var page = 0
    @Namespace private var ns

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                Text("Library").mono(.headlineLarge).foregroundStyle(Mono.text).frame(maxWidth: .infinity, alignment: .leading)
                IconButton(icon: "person.2", size: 20, frame: 44) { router.openParty() }
                    .accessibilityLabel("Parties")
                IconButton(icon: "clock.arrow.circlepath", size: 20, frame: 44) { router.open(.collection(.history)) }
                IconButton(icon: "gearshape", size: 20, frame: 44) { router.open(.settings) }
            }
            .padding(.leading, 20)
            .padding(.trailing, 8)
            .padding(.top, 16)
            .padding(.bottom, 4)
            PinnedRow()
            tabRow
            TabView(selection: $page) {
                LikedTracksPage().tag(0)
                AlbumsPage().tag(1)
                ArtistsPage().tag(2)
                PlaylistsPage().tag(3)
                DownloadsPage().tag(4)
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
        }
        .background(Mono.black)
        .hideNavBar()
    }

    private var libraryTabs: [LocalizedStringKey] {
        ["Liked Tracks", "Albums", "Artists", "Playlists and Mixes", "Downloads"]
    }

    private var tabRow: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 0) {
                    ForEach(Array(libraryTabs.enumerated()), id: \.offset) { i, title in
                        Button {
                            withAnimation(.spring(ratio: 0.9, stiffness: 400)) { page = i }
                        } label: {
                            Text(title)
                                .mono(.titleSmall)
                                .foregroundStyle(page == i ? Mono.text : Mono.muted)
                                .padding(.horizontal, 12)
                                .frame(height: 46)
                                .overlay(alignment: .bottom) {
                                    if page == i {
                                        Capsule()
                                            .fill(accent == Mono.defaultAccent ? Mono.text : accent)
                                            .frame(height: 3)
                                            .padding(.horizontal, 12)
                                            .matchedGeometryEffect(id: "indicator", in: ns)
                                    }
                                }
                        }
                        .buttonStyle(.plain)
                        .id(i)
                    }
                }
                .padding(.horizontal, 8)
            }
            .overlay(alignment: .bottom) { Rectangle().fill(Mono.line).frame(height: 1) }
            .onChange(of: page) { _, p in withAnimation { proxy.scrollTo(p, anchor: .center) } }
            .animation(.spring(ratio: 0.85, stiffness: 420), value: page)
        }
    }
}

private struct LikedTracksPage: View {
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerEngine.self) private var player
    @State private var query = ""

    var body: some View {
        let tracks = library.state.liked.map(\.value)
        let q = query.trimmingCharacters(in: .whitespaces)
        let shown = q.isEmpty ? tracks : PlaylistIO.filter(tracks, query: q).map { tracks[$0] }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                if tracks.isEmpty {
                    MessageState(icon: "heart", title: String(localized: "No liked tracks yet."), message: String(localized: "Tap the heart on any song to save it here."))
                        .padding(.top, 40)
                } else {
                    HStack(spacing: 10) {
                        Text(songCount(tracks.count)).mono(.bodyMedium).foregroundStyle(Mono.muted).frame(maxWidth: .infinity, alignment: .leading)
                        PillButton(title: String(localized: "Shuffle"), icon: "shuffle") { player.play(tracks, shuffle: true, from: String(localized: "Liked Tracks")) }
                        PillButton(title: String(localized: "Play"), icon: "play.fill", filled: true) { player.play(tracks, from: String(localized: "Liked Tracks")) }
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 16)
                    .padding(.bottom, 8)
                    LikedTracksList(tracks: tracks, shown: shown, query: $query)
                }
            }
        }
        .trackSelectable("library-liked", shown)
    }
}

private struct AlbumsPage: View {
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @State private var creating = false

    var body: some View {
        let folders = library.state.folders.filter(\.isAlbums).sorted { $0.createdAt > $1.createdAt }
        let hidden = Set(folders.flatMap(\.albums))
        ScrollView {
            if library.state.albums.isEmpty && folders.isEmpty {
                MessageState(icon: "square.stack", title: String(localized: "No liked albums yet."), message: String(localized: "Save albums to find them here.")).padding(.top, 40)
            } else {
                Button { router.open(.collection(.albums)) } label: {
                    HStack(spacing: 6) {
                        Text(albumCount(library.state.albums.count)).mono(.bodyMedium).foregroundStyle(Mono.muted)
                        Spacer()
                        Text("View list").mono(.titleSmall).foregroundStyle(Mono.text)
                        Image(systemName: "chevron.forward").font(.system(size: 12, weight: .semibold)).foregroundStyle(Mono.faint)
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 16)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                HStack { PillButton(title: String(localized: "New folder"), icon: "folder.badge.plus") { creating = true }; Spacer() }
                    .padding(.horizontal, 20)
                    .padding(.top, 12)
                AdaptiveCardGrid(minWidth: 150) { width in
                    ForEach(folders) { f in FolderCard(folder: f, width: width) { router.open(.folder(f.id)) } }
                    ForEach(library.state.albums.map(\.value).filter { !hidden.contains($0.id) }) { AlbumCard(album: $0, width: width) }
                }
            }
        }
        .sheet(isPresented: $creating) {
            FolderEditor(initial: nil) { name, cover in
                let f = library.createFolder(name: name, cover: cover, albums: true)
                creating = false
                router.open(.folder(f.id))
            }
        }
    }
}

private struct ArtistsPage: View {
    @Environment(LibraryStore.self) private var library

    var body: some View {
        ScrollView {
            if library.state.artists.isEmpty {
                MessageState(icon: "person", title: String(localized: "No liked artists yet."), message: String(localized: "Follow artists to find them here.")).padding(.top, 40)
            } else {
                AdaptiveCardGrid(minWidth: 104) { width in
                    ForEach(library.state.artists.map(\.value)) { ArtistCard(artist: $0, width: width) }
                }
            }
        }
    }
}

struct AdaptiveCardGrid<Content: View>: View {
    let minWidth: CGFloat
    @ViewBuilder let content: (CGFloat) -> Content

    var body: some View {
        GeometryReader { g in
            let avail = g.size.width - 40
            let gap = ThemeLook.space(14)
            let min = minWidth * ThemeLook.cardScale
            let count = max(1, Int((avail + gap) / (min + gap)))
            let width = floor((avail - CGFloat(count - 1) * gap) / CGFloat(count))
            LazyVGrid(columns: Array(repeating: GridItem(.fixed(width), spacing: gap, alignment: .top), count: count), alignment: .leading, spacing: ThemeLook.space(16)) {
                content(width)
            }
            .environment(\.gridCard, true)
            .padding(.horizontal, 20)
            .padding(.top, 16)
            .padding(.bottom, 16)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        }
        .frame(height: height)
    }

    @State private var height: CGFloat = 400
}

private struct PlaylistsPage: View {
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @State private var creating = false
    @State private var creatingSmart = false
    @State private var creatingFolder = false
    @State private var menu: String?

    var body: some View {
        let s = library.state
        let folders = s.folders.filter { !$0.isAlbums }.sorted { $0.createdAt > $1.createdAt }
        let pinned = s.pinned.compactMap { library.playlist($0) }
        let hidden = Set(s.folders.flatMap(\.playlists))
        let others = s.playlists.filter { !s.pinned.contains($0.id) && !hidden.contains($0.id) }.sorted { $0.updatedAt > $1.updatedAt }
        let empty = folders.isEmpty && s.playlists.isEmpty && s.saved.isEmpty
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        PillButton(title: String(localized: "New playlist"), icon: "plus") { creating = true }
                        PillButton(title: String(localized: "New smart playlist"), icon: "sparkles") { creatingSmart = true }
                        PillButton(title: String(localized: "New folder"), icon: "folder.badge.plus") { creatingFolder = true }
                        ImportPlaylistButton()
                    }
                    .padding(.horizontal, 20)
                }
                .padding(.top, 16)
                .padding(.bottom, 8)
                if empty {
                    MessageState(icon: "music.note.list", title: String(localized: "No liked playlists or mixes yet."), message: String(localized: "Create a playlist or save one to see it here."))
                        .padding(.top, 24)
                }
                ForEach(folders) { f in FolderRow(folder: f) { router.open(.folder(f.id)) } }
                ForEach(pinned) { p in
                    PlaylistMenuRow(playlist: p, pinned: true, action: { router.open(.playlist(p.id)) }, menu: { menu = p.id })
                }
                ForEach(others) { p in
                    PlaylistMenuRow(playlist: p, pinned: false, action: { router.open(.playlist(p.id)) }, menu: { menu = p.id })
                }
                if !s.saved.isEmpty {
                    Text("Saved playlists and mixes").mono(.titleMedium).foregroundStyle(Mono.muted)
                        .padding(.horizontal, 20).padding(.top, 20).padding(.bottom, 4)
                    ForEach(s.saved) { item in
                        ListRow(artwork: item.artwork, title: item.kind == .mix ? savedMixTitle(id: item.id, title: item.title) : item.title, subtitle: item.kind == .playlist ? savedPlaylistSubtitle(item) : savedMixSubtitle(item.subtitle ?? "")) {
                            router.open(item.kind == .playlist ? .playlist(item.id) : .mix(item.id))
                        }
                        .contextMenu {
                            Button(role: .destructive) {
                                library.setSaved(item, saved: false)
                                router.showToast(String(localized: "Removed from Library"))
                            } label: { Label("Remove from Library", systemImage: "minus.circle") }
                        }
                    }
                }
                Color.clear.frame(height: 8)
            }
        }
        .sheet(item: Binding(get: { menu.map(IdBox.init) }, set: { menu = $0?.id })) { box in
            PlaylistMenuSheet(playlistId: box.id)
        }
        .sheet(isPresented: $creating) {
            PlaylistEditor(initial: nil) { name, description, cover, isPublic in
                let p = library.createPlaylist(name: name, description: description, cover: cover, isPublic: isPublic)
                creating = false
                router.open(.playlist(p.id))
            }
        }
        .sheet(isPresented: $creatingSmart) {
            SmartPlaylistEditor(initial: nil) { name, rules in
                creatingSmart = false
                Task { router.open(.playlist(await library.createSmart(name: name, rules: rules).id)) }
            }
        }
        .sheet(isPresented: $creatingFolder) {
            FolderEditor(initial: nil) { name, cover in
                _ = library.createFolder(name: name, cover: cover)
                creatingFolder = false
            }
        }
    }
}

private struct DownloadsPage: View {
    @Environment(DownloadStore.self) private var downloads
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @Environment(\.accent) private var accent
    @State private var confirm = false
    @State private var free: Int64?

    var body: some View {
        let done = downloads.done.map(\.track)
        let pending = downloads.pending
        let failed = pending.filter { if case .failed = $0.state { true } else { false } }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                storage(count: done.count)
                    .padding(.horizontal, 20)
                    .padding(.top, 16)
                HStack(spacing: 10) {
                    if !done.isEmpty {
                        PillButton(title: String(localized: "Play"), icon: "play.fill", filled: true) { player.play(done, from: String(localized: "Downloads")) }
                        PillButton(title: String(localized: "Shuffle"), icon: "shuffle") { player.play(done, shuffle: true, from: String(localized: "Downloads")) }
                    }
                    Spacer(minLength: 0)
                    if !done.isEmpty {
                        Button("Export") { router.export = ExportRequest(ids: done.map(\.id), folders: true) }
                            .font(ThemeLook.fixed(size: 14, weight: .semibold))
                            .foregroundStyle(Mono.text)
                            .padding(.horizontal, 4)
                            .frame(height: 38)
                    }
                    if !downloads.entries.isEmpty {
                        Button("Remove all") { confirm = true }
                            .font(ThemeLook.fixed(size: 14, weight: .semibold))
                            .foregroundStyle(Mono.error)
                            .padding(.horizontal, 4)
                            .frame(height: 38)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.top, 16)
                .padding(.bottom, 8)
                if downloads.entries.isEmpty {
                    MessageState(icon: "arrow.down.circle", title: String(localized: "No downloads yet."), message: String(localized: "Tap the download button on an album or playlist, or choose Download from a song's menu."))
                        .padding(.top, 8)
                }
                if !pending.isEmpty {
                    HStack {
                        Text(failed.isEmpty ? "Downloading" : "Downloading · \(failed.count) failed").mono(.titleMedium).foregroundStyle(Mono.muted)
                        Spacer()
                        if !failed.isEmpty {
                            Button("Retry") { downloads.retry(failed.map(\.id)) }
                                .font(ThemeLook.fixed(size: 14, weight: .semibold)).foregroundStyle(Mono.text)
                        } else {
                            Button("Cancel") { downloads.cancel(pending.map(\.id)) }
                                .font(ThemeLook.fixed(size: 14, weight: .semibold)).foregroundStyle(Mono.muted)
                        }
                    }
                    .padding(.horizontal, 20).padding(.top, 16).padding(.bottom, 4)
                    ForEach(pending) { e in
                        TrackRow(track: e.track) {}
                    }
                }
                if !done.isEmpty {
                    Text("Downloaded").mono(.titleMedium).foregroundStyle(Mono.muted)
                        .padding(.horizontal, 20).padding(.top, 16).padding(.bottom, 4)
                    ForEach(Array(done.enumerated()), id: \.element.id) { i, t in
                        TrackRow(track: t) { player.play(done, start: i, from: String(localized: "Downloads")) }
                    }
                }
                Color.clear.frame(height: 8)
            }
        }
        .trackSelectable("downloads", pending.map(\.track) + done)
        .task(id: downloads.content.usedBytes) {
            free = (try? URL.homeDirectory.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage
        }
        .alert("Remove all downloads?", isPresented: $confirm) {
            Button("Cancel", role: .cancel) {}
            Button("Remove all", role: .destructive) {
                downloads.removeAll()
                router.showToast(String(localized: "Downloads removed"))
            }
        } message: {
            Text("\(downloads.entries.count) songs will be removed from this device. Your library isn't affected.")
        }
    }

    private func storage(count: Int) -> some View {
        let used = downloads.content.usedBytes
        let total = used + (free ?? 0)
        return VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Text(formatBytes(used)).mono(.headlineSmall).foregroundStyle(Mono.text)
                Text(verbatim: "· \(songCount(count))").mono(.bodyMedium).foregroundStyle(Mono.muted)
                Spacer()
                if let free { Text("\(formatBytes(free)) free").mono(.bodySmall).foregroundStyle(Mono.muted) }
            }
            GeometryReader { g in
                ZStack(alignment: .leading) {
                    Capsule().fill(Mono.line)
                    Capsule().fill(accent == Mono.defaultAccent ? Mono.text : accent)
                        .frame(width: total > 0 ? max(used > 0 ? 6 : 0, g.size.width * CGFloat(Double(used) / Double(total))) : 0)
                }
            }
            .frame(height: 6)
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Offline mode").mono(.titleMedium).foregroundStyle(Mono.text)
                    Text("Only play downloaded songs").mono(.bodySmall).foregroundStyle(Mono.muted)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Toggle("Offline mode", isOn: Binding(get: { downloads.offlineMode }, set: { downloads.setOffline($0) }))
                    .labelsHidden()
                    .toggleStyle(MonoToggleStyle())
                    .allowsHitTesting(false)
            }
            .contentShape(Rectangle())
            .onTapGesture { downloads.setOffline(!downloads.offlineMode) }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Offline mode")
            .accessibilityValue(downloads.offlineMode ? "On" : "Off")
            .accessibilityAddTraits(.isButton)
            .padding(.top, 6)
        }
        .padding(16)
        .background(Mono.elevated.opacity(0.6), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}

struct IdBox: Identifiable {
    let id: String
}

struct FolderScreen: View {
    let id: String
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var editing = false
    @State private var deleting = false
    @State private var adding = false
    @State private var menu: String?

    var body: some View {
        Group {
            if let folder = library.folder(id) {
                let lists = folder.playlists.compactMap { library.playlist($0) }
                let saved = Dictionary(library.state.albums.map { ($0.value.id, $0.value) }, uniquingKeysWith: { a, _ in a })
                let albums = folder.albums.compactMap { saved[$0] }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        HStack(spacing: 0) {
                            IconButton(icon: "chevron.backward", size: 18, frame: 44, glass: true) { dismiss() }
                            Spacer()
                            IconButton(icon: "pencil", size: 18, color: Mono.muted, frame: 44) { editing = true }
                            IconButton(icon: "trash", size: 18, color: Mono.muted, frame: 44) { deleting = true }
                        }
                        .padding(.horizontal, 4)
                        .padding(.top, 8)
                        HStack(spacing: 18) {
                            FolderCover(folder: folder).frame(width: 96, height: 96)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Folder").mono(.labelLarge).foregroundStyle(Mono.muted)
                                Text(folder.name).mono(.headlineMedium).foregroundStyle(Mono.text).lineLimit(2)
                                Text(folder.isAlbums ? albumCount(albums.count) : playlistCount(lists.count)).mono(.bodyMedium).foregroundStyle(Mono.muted)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 12)
                        PillButton(title: folder.isAlbums ? String(localized: "Add") : String(localized: "Add playlists"), icon: "plus") { adding = true }
                            .padding(.leading, 20)
                            .padding(.top, 4)
                            .padding(.bottom, 12)
                        if folder.isAlbums ? albums.isEmpty : lists.isEmpty {
                            MessageState(icon: "folder", title: String(localized: "This folder is empty."), message: folder.isAlbums ? nil : String(localized: "Add playlists here, or use a playlist's menu to move it into this folder."))
                                .padding(.top, 24)
                        }
                        if folder.isAlbums {
                            ForEach(albums) { a in
                                ListRow(artwork: a.cover, title: a.title, subtitle: a.artistLine) { router.open(.album(a.id)) }
                            }
                        } else { ForEach(lists) { p in
                            PlaylistMenuRow(playlist: p, pinned: library.isPinned(p.id), action: { router.open(.playlist(p.id)) }, menu: { menu = p.id })
                        } }
                    }
                }
                .sheet(isPresented: $editing) {
                    FolderEditor(initial: folder) { name, cover in
                        library.updateFolder(folder.id, name: name, cover: cover)
                        editing = false
                    }
                }
                .sheet(isPresented: $adding) { if folder.isAlbums { FolderAlbumsSheet(folder: folder) } else { AddToFolderSheet(folder: folder) } }
                .alert("Delete folder?", isPresented: $deleting) {
                    Button("Cancel", role: .cancel) {}
                    Button("Delete", role: .destructive) {
                        dismiss()
                        library.deleteFolder(folder.id)
                    }
                } message: {
                    if folder.isAlbums { Text(verbatim: folder.name) } else { Text("\"\(folder.name)\" will be deleted. Its playlists stay in your library.") }
                }
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .sheet(item: Binding(get: { menu.map(IdBox.init) }, set: { menu = $0?.id })) { box in
            PlaylistMenuSheet(playlistId: box.id)
        }
        .background(Mono.black)
        .hideNavBar()
    }
}
