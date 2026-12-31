import Foundation
import struct MonochromeCore.SmartRules
import Observation

@MainActor
@Observable
final class LibraryStore {
    private(set) var state = LibrarySnapshot()
    private(set) var apiRoot: String?
    private let data: MonoData
    @ObservationIgnored private var libraryRevision: UInt64 = 0
    @ObservationIgnored private var playlistsRevision: UInt64 = 0

    init(data: MonoData) {
        self.data = data
    }

    func load() {
        let (lib, r1) = data.library()
        let (pl, r2) = data.playlists()
        apply(lib, revision: r1, force: true)
        apply(pl, revision: r2, force: true)
        apiRoot = data.apiRoot()
    }

    func apply(_ c: LibraryContent, revision: UInt64, force: Bool = false) {
        guard force || revision >= libraryRevision else { return }
        libraryRevision = revision
        state.liked = c.liked
        state.albums = c.albums
        state.artists = c.artists
        state.history = c.history
        state.searches = c.searches
        state.recents = c.recents
        state.saved = c.saved
        state.quality = c.quality
        state.autoplay = c.autoplay
    }

    func apply(_ c: PlaylistsContent, revision: UInt64, force: Bool = false) {
        guard force || revision >= playlistsRevision else { return }
        playlistsRevision = revision
        state.playlists = c.playlists
        state.folders = c.folders
        state.pinned = c.pinned
    }

    func applyAPIRoot(_ root: String?) { apiRoot = root }

    private func run(_ c: LibraryCommand) {
        data.perform(c)
        switch c {
        case .updatePlaylist, .setPublic, .deletePlaylist, .removeTrack, .setOrder, .togglePin, .updateFolder, .deleteFolder, .moveToFolder, .addToFolder, .setFolderAlbums:
            refreshPlaylists()
        default:
            let (lib, r) = data.library()
            apply(lib, revision: r)
        }
    }

    func refreshPlaylists() {
        let (pl, r) = data.playlists()
        apply(pl, revision: r)
    }

    var likedIds: Set<String> { Set(state.liked.map(\.value.id)) }
    func isLiked(_ id: String) -> Bool { state.liked.contains { $0.value.id == id } }
    func isSaved(album id: String) -> Bool { state.albums.contains { $0.value.id == id } }
    func isFollowing(_ id: String) -> Bool { state.artists.contains { $0.value.id == id } }

    func toggleLike(_ track: Track) {
        ScrobbleHook.shared.liked(track, !isLiked(track.id))
        run(.toggleLike(track))
    }
    func toggleAlbum(_ album: Album) { run(.toggleAlbum(album)) }
    @discardableResult
    func likeAll(_ tracks: [Track]) -> Int {
        let liked = likedIds
        var seen = Set<String>()
        let fresh = tracks.filter { !liked.contains($0.id) && seen.insert($0.id).inserted }
        if !fresh.isEmpty { run(.setLiked(fresh, true)) }
        return fresh.count
    }
    func setLiked(_ tracks: [Track], _ on: Bool) {
        let liked = likedIds
        let changed = tracks.filter { liked.contains($0.id) != on }
        guard !changed.isEmpty else { return }
        changed.forEach { ScrobbleHook.shared.liked($0, on) }
        run(.setLiked(changed, on))
    }
    func toggleArtist(_ artist: Artist) { run(.toggleArtist(artist)) }
    func recordPlay(_ track: Track) { run(.recordPlay(track)) }
    func recordSearch(_ q: String) { run(.recordSearch(q.trimmingCharacters(in: .whitespacesAndNewlines))) }
    func removeSearch(_ q: String) { run(.removeSearch(q)) }
    func clearSearches() { run(.clearSearches) }

    func recordRecent(_ kind: ItemKind, id: String, title: String, subtitle: String? = nil, artwork: String? = nil) {
        run(.recordRecent(ItemRef(kind: kind, id: id, title: title, subtitle: subtitle, artwork: artwork)))
    }

    func clearRecents() { run(.clearRecents) }
    func clearHistory() { run(.clearHistory) }
    func setQuality(_ q: StreamQuality) { run(.setQuality(q)) }
    func setAutoplay(_ on: Bool) { run(.setAutoplay(on)) }

    func setAPIRoot(_ root: String?) {
        data.setAPIRoot(root)
        apiRoot = data.apiRoot()
    }

    func playlist(_ id: String) -> UserPlaylist? { state.playlists.first { $0.id == id } }
    func folder(_ id: String) -> UserFolder? { state.folders.first { $0.id == id } }
    func folderOf(_ playlistId: String) -> UserFolder? { state.folders.first { $0.playlists.contains(playlistId) } }
    func isPinned(_ id: String) -> Bool { state.pinned.contains(id) }
    func isSaved(ref id: String) -> Bool { state.saved.contains { $0.id == id } }

    func setSaved(_ item: ItemRef, saved: Bool) {
        data.setSaved(item, saved: saved)
        let (lib, r) = data.library()
        apply(lib, revision: r, force: true)
    }

    @discardableResult
    func createPlaylist(name: String, tracks: [Track] = [], description: String = "", cover: String? = nil, isPublic: Bool = false) -> UserPlaylist {
        let p = data.createPlaylist(
            name: name.trimmingCharacters(in: .whitespaces), tracks: tracks,
            description: description.trimmingCharacters(in: .whitespaces),
            cover: cover?.trimmingCharacters(in: .whitespaces).nilIfEmpty, isPublic: isPublic
        )
        refreshPlaylists()
        return p
    }

    func smartCount(_ rules: SmartRules) async -> Int? { await data.smartCount(rules) }

    func createSmart(name: String, rules: SmartRules) async -> UserPlaylist {
        let p = await data.createSmart(name: name, rules: rules)
        refreshPlaylists()
        return p
    }

    func editSmart(_ id: String, name: String, rules: SmartRules) async {
        await data.editSmart(id, name: name, rules: rules)
        refreshPlaylists()
    }

    func refreshSmart(_ id: String) async {
        await data.refreshSmart(id)
        refreshPlaylists()
    }

    func createLinked(name: String, description: String, isPublic: Bool, list: LinkedList) -> UserPlaylist? {
        let p = data.playlistIO?.createLinked(
            name: name.trimmingCharacters(in: .whitespaces), description: description.trimmingCharacters(in: .whitespaces), isPublic: isPublic, list: list
        )
        refreshPlaylists()
        return p
    }

    func checkLink(_ id: String, manual: Bool) async throws -> (added: Int, missing: [ImportEntry]) {
        guard let io = data.playlistIO else { return (0, []) }
        let r = try await io.checkLink(id, manual: manual)
        refreshPlaylists()
        return r
    }

    func stopLink(_ id: String) {
        data.playlistIO?.stopLink(id)
        refreshPlaylists()
    }

    func createPlaylists(_ lists: [ImportedList], description: String, isPublic: Bool) -> [UserPlaylist] {
        let made = data.createPlaylists(lists, description: description.trimmingCharacters(in: .whitespaces), isPublic: isPublic)
        refreshPlaylists()
        return made
    }

    func updatePlaylist(_ id: String, name: String, description: String, cover: String?, isPublic: Bool) {
        run(.updatePlaylist(
            id: id, name: name.trimmingCharacters(in: .whitespaces), description: description.trimmingCharacters(in: .whitespaces),
            cover: cover?.trimmingCharacters(in: .whitespaces).nilIfEmpty, isPublic: isPublic
        ))
    }

    func setPublic(_ id: String, _ on: Bool) { run(.setPublic(id, on)) }
    func deletePlaylist(_ id: String) { run(.deletePlaylist(id)) }

    @discardableResult
    func createFolder(name: String, cover: String? = nil, albums: Bool = false) -> UserFolder {
        let f = data.createFolder(name: name.trimmingCharacters(in: .whitespaces), cover: cover?.trimmingCharacters(in: .whitespaces).nilIfEmpty, albums: albums)
        refreshPlaylists()
        return f
    }

    func updateFolder(_ id: String, name: String, cover: String?) {
        run(.updateFolder(id: id, name: name.trimmingCharacters(in: .whitespaces), cover: cover?.trimmingCharacters(in: .whitespaces).nilIfEmpty))
    }

    func deleteFolder(_ id: String) { run(.deleteFolder(id)) }
    func moveToFolder(_ playlistId: String, _ folderId: String?) { run(.moveToFolder(playlistId, folderId)) }
    func addToFolder(_ folderId: String, _ ids: [String]) { run(.addToFolder(folderId, ids)) }
    func setFolderAlbums(_ folderId: String, _ ids: [String]) { run(.setFolderAlbums(folderId, ids)) }

    func addTracks(_ id: String, _ tracks: [Track]) -> Int {
        let n = data.addTracks(tracks, to: id)
        refreshPlaylists()
        return n
    }

    func removeTrack(_ id: String, _ trackId: String, at index: Int) { run(.removeTrack(id, trackId, index)) }
    func setOrder(_ id: String, _ tracks: [SavedTrack]) { run(.setOrder(id, tracks)) }
    func togglePin(_ id: String) { run(.togglePin(id)) }
}

extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
