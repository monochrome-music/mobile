import SwiftUI

extension UserPlaylist {
    var subtitle: String { [String(localized: "Playlist"), songCount(tracks.count)].joined(separator: " · ") }
}

extension UserFolder {
    var subtitle: String { [String(localized: "Folder"), count].joined(separator: " · ") }
    var count: String { isAlbums ? albumCount(albums.count) : playlistCount(playlists.count) }
}

func isImageURL(_ s: String) -> Bool {
    guard let u = URL(string: s.trimmingCharacters(in: .whitespaces)), let scheme = u.scheme?.lowercased() else { return false }
    return (scheme == "https" || scheme == "http") && u.host != nil
}

struct PlaylistCover: View {
    let playlist: UserPlaylist
    var radius: CGFloat = 4

    var body: some View {
        let images = playlist.images
        if let cover = playlist.cover {
            Artwork(url: cover, radius: radius, pixels: 320)
        } else if images.count < 4 {
            Artwork(url: images.first, radius: radius, pixels: 320)
        } else {
            Grid(horizontalSpacing: 0, verticalSpacing: 0) {
                GridRow { Artwork(url: images[0], radius: 0, pixels: 160); Artwork(url: images[1], radius: 0, pixels: 160) }
                GridRow { Artwork(url: images[2], radius: 0, pixels: 160); Artwork(url: images[3], radius: 0, pixels: 160) }
            }
            .background(Mono.raised)
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
        }
    }
}

struct FolderCover: View {
    let folder: UserFolder

    var body: some View {
        if let cover = folder.cover {
            Artwork(url: cover, radius: 4, pixels: 320)
        } else {
            RoundedRectangle(cornerRadius: 4, style: .continuous)
                .fill(Mono.elevated)
                .overlay(Image(systemName: "folder.fill").font(.system(size: 24)).foregroundStyle(Mono.muted))
        }
    }
}

struct FolderCard: View {
    let folder: UserFolder
    let width: CGFloat
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 2) {
                FolderCover(folder: folder).frame(width: width, height: width).padding(.bottom, 6)
                Text(folder.name).mono(.titleSmall).foregroundStyle(Mono.text).lineLimit(1)
                Text(folder.count).mono(.bodySmall).foregroundStyle(Mono.muted).lineLimit(1)
            }
            .frame(width: width, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
    }
}

struct FolderRow: View {
    let folder: UserFolder
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                FolderCover(folder: folder).frame(width: 56, height: 56)
                VStack(alignment: .leading, spacing: 2) {
                    Text(folder.name).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                    Text(folder.subtitle).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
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

struct PlaylistMenuRow: View {
    let playlist: UserPlaylist
    let pinned: Bool
    let action: () -> Void
    let menu: () -> Void

    var body: some View {
        HStack(spacing: 14) {
            PlaylistCover(playlist: playlist).frame(width: 56, height: 56)
            VStack(alignment: .leading, spacing: 2) {
                Text(playlist.name).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                HStack(spacing: 4) {
                    if pinned { Image(systemName: "pin.fill").font(.system(size: 11)).foregroundStyle(Mono.text) }
                    Text(playlist.subtitle).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            IconButton(icon: "ellipsis", size: 17, color: Mono.muted, frame: 44, action: menu)
        }
        .padding(.leading, 20)
        .padding(.trailing, 4)
        .padding(.vertical, 8)
        .contentShape(Rectangle())
        .onTapGesture(perform: action)
        .onLongPressGesture(perform: menu)
    }
}

struct SheetHeader: View {
    let artwork: AnyView
    let title: String
    let subtitle: String

    var body: some View {
        HStack(spacing: 14) {
            artwork
            VStack(alignment: .leading, spacing: 2) {
                Text(title).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                Text(subtitle).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(20)
    }
}

struct SheetAction: View {
    let icon: String
    let label: String
    var tint: Color = Mono.muted
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 18) {
                Image(systemName: icon).font(.system(size: 19)).foregroundStyle(tint).frame(width: 24)
                Text(label).mono(.bodyLarge).foregroundStyle(Mono.text)
                Spacer()
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 14)
            .contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle())
    }
}

struct RowPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(Mono.text.opacity(configuration.isPressed ? 0.06 : 0))
    }
}

private struct SizedSheet: ViewModifier {
    @State private var height: CGFloat = 300

    func body(content: Content) -> some View {
        content
            .fixedSize(horizontal: false, vertical: true)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
            .frame(maxHeight: .infinity, alignment: .top)
            .presentationDetents([.height(height)])
            .presentationDragIndicator(.visible)
            .sheetChrome()
    }
}

extension View {
    func sizedSheet() -> some View { modifier(SizedSheet()) }
}

struct TrackMenuSheet: View {
    let track: Track
    @Environment(AppModel.self) private var model
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @Environment(DownloadStore.self) private var downloads
    @Environment(PartyStore.self) private var party
    @Environment(\.dismiss) private var dismiss
    @State private var loadingAlbum = false

    var body: some View {
        let liked = library.isLiked(track.id)
        let download = downloads.entry(track.id)
        VStack(spacing: 0) {
            SheetHeader(artwork: AnyView(Artwork(url: track.cover, radius: 4, pixels: 160).frame(width: 52, height: 52)), title: track.title, subtitle: track.artistLine)
                .padding(.top, 8)
            Divider().overlay(Mono.line)
            Color.clear.frame(height: 6)
            SheetAction(icon: liked ? "heart.fill" : "heart", label: liked ? String(localized: "Remove from Liked Songs") : String(localized: "Add to Liked Songs")) {
                act { library.toggleLike(track) }
            }
            SheetAction(icon: "plus.circle", label: String(localized: "Add to playlist…")) { addToPlaylist([track]) }
            if track.playable {
                switch download?.state {
                case nil:
                    SheetAction(icon: "arrow.down.circle", label: String(localized: "Download")) {
                        act { downloads.download([track]); router.showToast(String(localized: "Downloading")) }
                    }
                case .queued?, .running?:
                    SheetAction(icon: "xmark.circle", label: downloadLabel) {
                        act { downloads.cancel([track.id]) }
                    }
                case .failed?:
                    SheetAction(icon: "arrow.clockwise.circle", label: String(localized: "Retry download"), tint: Mono.error) {
                        act { downloads.retry([track.id]) }
                    }
                    SheetAction(icon: "trash", label: String(localized: "Remove download")) {
                        act { downloads.remove([track.id]); router.showToast(String(localized: "Download removed")) }
                    }
                case .done?:
                    SheetAction(icon: "arrow.down.circle.fill", label: String(localized: "Remove download"), tint: model.accent) {
                        act { downloads.remove([track.id]); router.showToast(String(localized: "Download removed")) }
                    }
                    SheetAction(icon: "square.and.arrow.down", label: String(localized: "Export to Files")) {
                        act { router.export = ExportRequest(ids: [track.id], folders: false) }
                    }
                }
            }
            if let albumId = track.albumId {
                SheetAction(icon: "rectangle.stack.badge.plus", label: loadingAlbum ? String(localized: "Loading album…") : String(localized: "Add album to playlist…")) {
                    guard !loadingAlbum else { return }
                    loadingAlbum = true
                    Task {
                        let page = try? await model.data.album(albumId)
                        loadingAlbum = false
                        if let tracks = page?.tracks, !tracks.isEmpty { addToPlaylist(tracks) } else { router.showToast(String(localized: "Couldn't load album")) }
                    }
                }
            }
            if !party.following {
                SheetAction(icon: "text.line.first.and.arrowtriangle.forward", label: String(localized: "Play next")) {
                    act { player.playNext(track); router.showToast(String(localized: "Playing next")) }
                }
                SheetAction(icon: "text.badge.plus", label: String(localized: "Add to queue")) {
                    act { player.addToQueue(track); router.showToast(String(localized: "Added to queue")) }
                }
            }
            if party.state != nil, track.playable {
                SheetAction(icon: "person.2", label: String(localized: "Request in party")) { act { party.request(track) } }
            }
            if track.playable, !isUnreleasedTrackId(track.id) {
                if !party.following {
                    SheetAction(icon: "dot.radiowaves.left.and.right", label: String(localized: "Start radio")) { act { model.startRadio([track], title: track.title, type: "track") } }
                }
                SheetAction(icon: "square.stack.3d.down.right", label: String(localized: "Start mix")) { act { router.open(.mix(MixIds.track(track.id))) } }
            }
            if let albumId = track.albumId {
                SheetAction(icon: "square.stack", label: String(localized: "Go to album")) { act { router.open(.album(albumId)) } }
            }
            ForEach(track.linkedArtists, id: \.id) { artist in
                SheetAction(icon: "person", label: track.artistAction(String(localized: "Go to artist"), artist)) { act { router.open(.artist(artist.id)) } }
            }
            ShareLink(item: "\(track.title) — \(track.artistLine)\nhttps://monochrome.st/track/\(track.id.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "-_.~:"))) ?? track.id)") {
                HStack(spacing: 18) {
                    Image(systemName: "square.and.arrow.up").font(.system(size: 19)).foregroundStyle(Mono.muted).frame(width: 24)
                    Text("Share").mono(.bodyLarge).foregroundStyle(Mono.text)
                    Spacer()
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
                .contentShape(Rectangle())
            }
            .buttonStyle(RowPressStyle())
            SourceAction(track: track)
            CoverActions(target: CoverTarget(kind: .track, id: track.id, original: track.artwork))
            TrackMenuExtras(track: track)
            Color.clear.frame(height: 8)
        }
        .menuSheet()
    }

    private func act(_ block: () -> Void) {
        block()
        dismiss()
    }

    private var downloadLabel: String {
        guard let p = downloads.progress[track.id] else { return String(localized: "Cancel download") }
        return String(localized: "Cancel download · \(p.formatted(.percent.precision(.fractionLength(0))))")
    }

    private func addToPlaylist(_ tracks: [Track]) {
        dismiss()
        Task {
            try? await Task.sleep(for: .milliseconds(450))
            router.addToPlaylist = tracks
        }
    }
}

struct AddToPlaylistSheet: View {
    let tracks: [Track]
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var creating = false

    var body: some View {
        let ordered = ordered
        VStack(alignment: .leading, spacing: 0) {
            Text("Add \(tracks.count) songs to playlist")
                .mono(.titleMedium)
                .foregroundStyle(Mono.text)
                .padding(20)
                .padding(.top, 8)
            Divider().overlay(Mono.line)
            ScrollView {
                VStack(spacing: 0) {
                    Button { creating = true } label: {
                        HStack(spacing: 14) {
                            RoundedRectangle(cornerRadius: 4).fill(Mono.elevated).frame(width: 48, height: 48)
                                .overlay(Image(systemName: "plus").font(.system(size: 20, weight: .medium)).foregroundStyle(Mono.text))
                            Text("New playlist").mono(.titleMedium).foregroundStyle(Mono.text)
                            Spacer()
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 10)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(RowPressStyle())
                    ForEach(ordered) { p in
                        let contains = tracks.count == 1 && p.tracks.contains { $0.track.id == tracks[0].id }
                        Button { add(to: p) } label: {
                            HStack(spacing: 14) {
                                PlaylistCover(playlist: p).frame(width: 48, height: 48)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(p.name).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                                    Text(contains ? String(localized: "Already added") : songCount(p.tracks.count)).mono(.bodyMedium).foregroundStyle(Mono.muted)
                                }
                                Spacer()
                            }
                            .padding(.horizontal, 20)
                            .padding(.vertical, 8)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(RowPressStyle())
                    }
                    if ordered.isEmpty {
                        HStack(spacing: 12) {
                            Image(systemName: "music.note.list").font(.system(size: 17)).foregroundStyle(Mono.faint)
                            Text("You don't have any playlists yet.").mono(.bodyMedium).foregroundStyle(Mono.muted)
                            Spacer()
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 12)
                    }
                }
                .padding(.bottom, 8)
            }
        }
        .presentationDetents(ordered.count > 5 ? [.medium, .large] : [.medium])
        .presentationDragIndicator(.visible)
        .sheetChrome()
        .sheet(isPresented: $creating) {
            PlaylistEditor(initial: nil) { name, description, cover, isPublic in
                let p = library.createPlaylist(name: name, tracks: tracks, description: description, cover: cover, isPublic: isPublic)
                router.showToast(String(localized: "Added to \(p.name)"))
                creating = false
                dismiss()
            }
        }
    }

    private var ordered: [UserPlaylist] {
        let s = library.state
        let pins = s.pinned.compactMap { library.playlist($0) }
        return (pins + s.playlists.filter { !s.pinned.contains($0.id) }.sorted { $0.updatedAt > $1.updatedAt }).filter { $0.smart == nil }
    }

    private func add(to p: UserPlaylist) {
        let added = library.addTracks(p.id, tracks)
        router.showToast(added == 0 ? String(localized: "Already in \(p.name)") : String(localized: "Added \(added) songs to \(p.name)"))
        dismiss()
    }
}

struct EditorField: View {
    let label: String
    @Binding var text: String
    var axis: Axis = .horizontal
    var keyboard: UIKeyboardType = .default
    var error = false
    var hint: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(label).mono(.labelMedium).foregroundStyle(error ? Mono.error : Mono.muted)
            TextField("", text: $text, axis: axis)
                .accessibilityLabel(label)
                .font(ThemeLook.fixed(size: 16))
                .foregroundStyle(Mono.text)
                .tint(Mono.text)
                .keyboardType(keyboard)
                .textInputAutocapitalization(keyboard == .URL ? .never : .sentences)
                .autocorrectionDisabled(keyboard == .URL)
                .lineLimit(axis == .vertical ? 2...5 : 1...1)
                .padding(.horizontal, 14)
                .padding(.vertical, 12)
                .glassField(radius: 10)
                .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(error ? Mono.error : .clear, lineWidth: 1))
            if let hint {
                Text(hint).mono(.bodySmall).foregroundStyle(error ? Mono.error : Mono.faint)
            }
        }
    }
}

struct EditorScaffold<Content: View>: View {
    let title: String
    let confirm: String
    let canSave: Bool
    let onSave: () -> Void
    @ViewBuilder let content: Content
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) { content }
                    .padding(20)
            }
            .scrollDismissesKeyboard(.interactively)
            .background(Mono.raised)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.foregroundStyle(Mono.muted)
                }
                .solidWithoutGlass()
                ToolbarItem(placement: .confirmationAction) {
                    Button(confirm, action: onSave).foregroundStyle(canSave ? Mono.text : Mono.faint).disabled(!canSave).fontWeight(.semibold)
                }
                .solidWithoutGlass()
            }
            .sheetBarBackground()
        }
        .presentationDetents([.large])
        .sheetChrome()
    }
}

struct PlaylistEditor: View {
    let initial: UserPlaylist?
    let onSave: (String, String, String?, Bool) -> Void
    @State private var name = ""
    @State private var description = ""
    @State private var cover = ""
    @State private var isPublic = false
    @State private var loaded = false

    var body: some View {
        let coverInvalid = !cover.trimmingCharacters(in: .whitespaces).isEmpty && !isImageURL(cover)
        let canSave = !name.trimmingCharacters(in: .whitespaces).isEmpty && !coverInvalid
        EditorScaffold(title: initial == nil ? String(localized: "New playlist") : String(localized: "Edit playlist"), confirm: initial == nil ? String(localized: "Create") : String(localized: "Save"), canSave: canSave) {
            onSave(name.trimmingCharacters(in: .whitespaces), description, cover.trimmingCharacters(in: .whitespaces).nilIfEmpty, isPublic)
        } content: {
            EditorField(label: String(localized: "Name"), text: Binding(get: { name }, set: { name = String($0.prefix(100)) }))
            EditorField(label: String(localized: "Description"), text: Binding(get: { description }, set: { description = String($0.prefix(500)) }), axis: .vertical)
            EditorField(label: String(localized: "Cover image URL"), text: $cover, keyboard: .URL, error: coverInvalid, hint: coverInvalid ? String(localized: "Use an https:// image link") : String(localized: "Leave empty to use album covers"))
            Toggle(isOn: $isPublic) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Public").mono(.titleSmall).foregroundStyle(Mono.text)
                    Text("Anyone with the link can view it").mono(.bodySmall).foregroundStyle(Mono.muted)
                }
            }
            .toggleStyle(LabeledMonoToggle())
            .padding(.vertical, 4)
        }
        .onAppear {
            guard !loaded, let p = initial else { return }
            loaded = true
            name = p.name
            description = p.description ?? ""
            cover = p.cover ?? ""
            isPublic = p.isPublic
        }
    }
}

struct LabeledMonoToggle: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack {
            configuration.label.frame(maxWidth: .infinity, alignment: .leading)
            Toggle("", isOn: configuration.$isOn).labelsHidden().toggleStyle(MonoToggleStyle())
        }
        .contentShape(Rectangle())
        .onTapGesture { configuration.isOn.toggle() }
    }
}

struct FolderEditor: View {
    let initial: UserFolder?
    let onSave: (String, String?) -> Void
    @State private var name = ""
    @State private var cover = ""
    @State private var loaded = false

    var body: some View {
        let coverInvalid = !cover.trimmingCharacters(in: .whitespaces).isEmpty && !isImageURL(cover)
        let canSave = !name.trimmingCharacters(in: .whitespaces).isEmpty && !coverInvalid
        EditorScaffold(title: initial == nil ? String(localized: "New folder") : String(localized: "Edit folder"), confirm: initial == nil ? String(localized: "Create") : String(localized: "Save"), canSave: canSave) {
            onSave(name.trimmingCharacters(in: .whitespaces), cover.trimmingCharacters(in: .whitespaces).nilIfEmpty)
        } content: {
            EditorField(label: String(localized: "Name"), text: Binding(get: { name }, set: { name = String($0.prefix(100)) }))
            EditorField(label: String(localized: "Cover image URL"), text: $cover, keyboard: .URL, error: coverInvalid, hint: coverInvalid ? String(localized: "Use an https:// image link") : String(localized: "Optional"))
        }
        .onAppear {
            guard !loaded, let f = initial else { return }
            loaded = true
            name = f.name
            cover = f.cover ?? ""
        }
    }
}

struct PlaylistMenuSheet: View {
    let playlistId: String
    @Environment(AppModel.self) private var model
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var picking = false
    @State private var creating = false

    var body: some View {
        if let playlist = library.playlist(playlistId) {
            let current = library.folderOf(playlist.id)
            let pinned = library.isPinned(playlist.id)
            VStack(alignment: .leading, spacing: 0) {
                SheetHeader(artwork: AnyView(PlaylistCover(playlist: playlist).frame(width: 48, height: 48)), title: playlist.name, subtitle: current.map { String(localized: "In \($0.name)") } ?? playlist.subtitle)
                    .padding(.top, 8)
                Divider().overlay(Mono.line)
                if !picking {
                    SheetAction(icon: pinned ? "pin.slash" : "pin", label: pinned ? String(localized: "Unpin") : String(localized: "Pin to top")) {
                        library.togglePin(playlist.id)
                        dismiss()
                    }
                    if !playlist.tracks.isEmpty {
                        SheetAction(icon: "dot.radiowaves.left.and.right", label: String(localized: "Start radio")) { model.startRadio(playlist.tracks.map(\.track), title: playlist.name, type: "playlist"); dismiss() }
                    }
                    SheetAction(icon: "folder", label: current == nil ? String(localized: "Move to folder") : String(localized: "Move to another folder")) {
                        withAnimation(.spring(ratio: 0.9, stiffness: 400)) { picking = true }
                    }
                    if let current {
                        SheetAction(icon: "folder.badge.minus", label: String(localized: "Remove from \(current.name)")) {
                            library.moveToFolder(playlist.id, nil)
                            router.showToast(String(localized: "Removed from \(current.name)"))
                            dismiss()
                        }
                    }
                } else {
                    Text("Move to folder").mono(.labelLarge).foregroundStyle(Mono.muted).padding(.leading, 20).padding(.top, 14).padding(.bottom, 4)
                    SheetAction(icon: "folder.badge.plus", label: String(localized: "New folder")) { creating = true }
                    ForEach(library.state.folders.filter { !$0.isAlbums }) { f in
                        Button {
                            if f.id != current?.id {
                                library.moveToFolder(playlist.id, f.id)
                                router.showToast(String(localized: "Moved to \(f.name)"))
                            }
                            dismiss()
                        } label: {
                            HStack(spacing: 14) {
                                FolderCover(folder: f).frame(width: 44, height: 44)
                                Text(f.name).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                                Spacer()
                                if f.id == current?.id { Image(systemName: "checkmark").foregroundStyle(Mono.text) }
                            }
                            .padding(.horizontal, 20)
                            .padding(.vertical, 8)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(RowPressStyle())
                    }
                }
                Color.clear.frame(height: 8)
            }
            .sizedSheet()
            .sheet(isPresented: $creating) {
                FolderEditor(initial: nil) { name, cover in
                    let f = library.createFolder(name: name, cover: cover)
                    library.moveToFolder(playlist.id, f.id)
                    router.showToast(String(localized: "Moved to \(f.name)"))
                    creating = false
                    dismiss()
                }
            }
        } else {
            Color.clear.onAppear { dismiss() }
        }
    }
}

struct FolderAlbumsSheet: View {
    let folder: UserFolder
    @Environment(LibraryStore.self) private var library
    @Environment(\.dismiss) private var dismiss
    @State private var chosen: [String]

    init(folder: UserFolder) {
        self.folder = folder
        _chosen = State(initialValue: folder.albums)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text("Add to \(folder.name)").mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                Spacer()
                Button("Save") {
                    library.setFolderAlbums(folder.id, chosen)
                    dismiss()
                }
                .font(ThemeLook.fixed(size: 15, weight: .semibold))
                .foregroundStyle(Mono.text)
                .padding(.horizontal, 12)
                .frame(height: 40)
            }
            .padding(.leading, 20)
            .padding(.trailing, 8)
            .padding(.vertical, 8)
            .padding(.top, 12)
            Divider().overlay(Mono.line)
            if library.state.albums.isEmpty {
                Text("No liked albums yet.").mono(.bodyMedium).foregroundStyle(Mono.muted).padding(20)
            }
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(library.state.albums.map(\.value)) { a in
                        let on = chosen.contains(a.id)
                        Button {
                            if on { chosen.removeAll { $0 == a.id } } else { chosen.append(a.id) }
                        } label: {
                            HStack(spacing: 14) {
                                Artwork(url: a.cover, radius: 4, pixels: 160).frame(width: 48, height: 48)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(a.title).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                                    Text(a.artistLine).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
                                }
                                Spacer()
                                Circle().fill(on ? Mono.text : Mono.elevated).frame(width: 24, height: 24)
                                    .overlay { if on { Image(systemName: "checkmark").font(.system(size: 12, weight: .bold)).foregroundStyle(Mono.onText) } }
                            }
                            .padding(.horizontal, 20)
                            .padding(.vertical, 8)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(RowPressStyle())
                        .accessibilityAddTraits(on ? .isSelected : [])
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .sheetChrome()
    }
}

struct AddToFolderSheet: View {
    let folder: UserFolder
    @Environment(LibraryStore.self) private var library
    @Environment(\.dismiss) private var dismiss
    @State private var chosen: [String] = []

    var body: some View {
        let candidates = library.state.playlists.filter { !folder.playlists.contains($0.id) }.sorted { $0.updatedAt > $1.updatedAt }
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text("Add to \(folder.name)").mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                Spacer()
                Button("Add") {
                    library.addToFolder(folder.id, chosen)
                    dismiss()
                }
                .font(ThemeLook.fixed(size: 15, weight: .semibold))
                .foregroundStyle(chosen.isEmpty ? Mono.faint : Mono.text)
                .disabled(chosen.isEmpty)
                .padding(.horizontal, 12)
                .frame(height: 40)
            }
            .padding(.leading, 20)
            .padding(.trailing, 8)
            .padding(.vertical, 8)
            .padding(.top, 12)
            Divider().overlay(Mono.line)
            if candidates.isEmpty {
                Text("All your playlists are already in this folder.").mono(.bodyMedium).foregroundStyle(Mono.muted).padding(20)
            }
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(candidates) { p in
                        let on = chosen.contains(p.id)
                        let elsewhere = library.folderOf(p.id)
                        Button {
                            if on { chosen.removeAll { $0 == p.id } } else { chosen.append(p.id) }
                        } label: {
                            HStack(spacing: 14) {
                                PlaylistCover(playlist: p).frame(width: 48, height: 48)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(p.name).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                                    Text(elsewhere.map { String(localized: "In \($0.name)") } ?? p.subtitle).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
                                }
                                Spacer()
                                Circle().fill(on ? Mono.text : Mono.elevated).frame(width: 24, height: 24)
                                    .overlay { if on { Image(systemName: "checkmark").font(.system(size: 12, weight: .bold)).foregroundStyle(Mono.onText) } }
                            }
                            .padding(.horizontal, 20)
                            .padding(.vertical, 8)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(RowPressStyle())
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .sheetChrome()
    }
}
