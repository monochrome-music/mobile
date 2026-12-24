import Foundation
import MonochromeCore
import Observation
import SwiftUI

struct BlockedItem: Identifiable, Hashable {
    let id: String
    let title: String
    let artist: String
    let at: Date
}

struct Pin: Identifiable, Hashable {
    let kind: String
    let itemId: String
    let name: String
    let cover: String?
    var id: String { kind + ":" + itemId }

    var route: Route? {
        switch kind {
        case "album": .album(itemId)
        case "artist": .artist(itemId)
        case "playlist", "user-playlist": .playlist(itemId)
        default: nil
        }
    }
}

struct PlaylistSlot: Equatable {
    let id: String
    let index: Int
}

extension EnvironmentValues {
    @Entry var playlistSlot: PlaylistSlot?
    @Entry var selectionScope: String?
}

@MainActor
@Observable
final class MenuStore {
    static let shared = MenuStore()

    private(set) var artists: [BlockedItem] = []
    private(set) var albums: [BlockedItem] = []
    private(set) var tracks: [BlockedItem] = []
    private(set) var pins: [Pin] = []
    @ObservationIgnored var slot: PlaylistSlot?
    @ObservationIgnored private var core: MonoCore?
    private var trackIds: Set<String> = []
    private var albumIds: Set<String> = []
    private var artistIds: Set<String> = []

    func attach(_ data: MonoData) {
        core = (data as? CoreData)?.core
        refresh()
    }

    private func refresh() {
        guard let core else { return }
        let s = core.blocking().state()
        let at = { (ms: Int64) in Date(timeIntervalSince1970: Double(ms) / 1000) }
        artists = s.artists.reversed().map { BlockedItem(id: $0.id, title: $0.name, artist: "", at: at($0.blockedAt)) }
        albums = s.albums.reversed().map { BlockedItem(id: $0.id, title: $0.title, artist: $0.artist, at: at($0.blockedAt)) }
        tracks = s.tracks.reversed().map { BlockedItem(id: $0.id, title: $0.title, artist: $0.artist, at: at($0.blockedAt)) }
        trackIds = Set(tracks.map(\.id))
        albumIds = Set(albums.map(\.id))
        artistIds = Set(artists.map(\.id))
        pins = core.pins().list().map { Pin(kind: $0.kind, itemId: $0.id, name: $0.name, cover: $0.cover) }
    }

    var hasBlocked: Bool { !(artists.isEmpty && albums.isEmpty && tracks.isEmpty) }

    func hides(_ t: Track) -> Bool {
        guard hasBlocked else { return false }
        return trackIds.contains(t.id) || t.albumId.map(albumIds.contains) == true || t.artists.contains { !$0.id.isEmpty && artistIds.contains($0.id) }
    }

    func hides(_ a: Album) -> Bool {
        albumIds.contains(a.id) || a.artists.contains { !$0.id.isEmpty && artistIds.contains($0.id) }
    }

    func isBlocked(track id: String) -> Bool { trackIds.contains(id) }
    func isBlocked(album id: String) -> Bool { albumIds.contains(id) }
    func isBlocked(artist id: String) -> Bool { artistIds.contains(id) }

    func toggleBlock(_ t: Track) -> String {
        guard let b = core?.blocking() else { return "" }
        let blocked = isBlocked(track: t.id)
        if blocked { b.unblockTrack(id: t.id) } else { b.blockTrack(track: .init(t)) }
        refresh()
        return blocked ? String(localized: "Unblocked track: \(t.title)") : String(localized: "Blocked track: \(t.title)")
    }

    func toggleBlock(_ a: Album) -> String {
        guard let b = core?.blocking() else { return "" }
        let blocked = isBlocked(album: a.id)
        if blocked { b.unblockAlbum(id: a.id) } else { b.blockAlbum(album: .init(a)) }
        refresh()
        return blocked ? String(localized: "Unblocked album: \(a.title)") : String(localized: "Blocked album: \(a.title)")
    }

    func toggleBlock(artist a: ArtistRef) -> String {
        guard let b = core?.blocking() else { return "" }
        let blocked = isBlocked(artist: a.id)
        if blocked { b.unblockArtist(id: a.id) } else { b.blockArtist(artist: .init(a)) }
        refresh()
        return blocked ? String(localized: "Unblocked artist: \(a.name)") : String(localized: "Blocked artist: \(a.name)")
    }

    func unblock(track id: String) { core?.blocking().unblockTrack(id: id); refresh() }
    func unblock(album id: String) { core?.blocking().unblockAlbum(id: id); refresh() }
    func unblock(artist id: String) { core?.blocking().unblockArtist(id: id); refresh() }
    func unblockAll() { core?.blocking().clearAll(); refresh() }

    func isPinned(_ kind: String, _ id: String) -> Bool { pins.contains { $0.kind == kind && $0.itemId == id } }

    func togglePin(_ kind: String, id: String, name: String, cover: String?) -> Bool {
        guard let core else { return false }
        let on = core.pins().toggle(item: PinnedItem(id: id, kind: kind, name: name, cover: cover, href: "", pinnedAt: 0))
        refresh()
        return on
    }

    func unpin(_ pin: Pin) {
        _ = togglePin(pin.kind, id: pin.itemId, name: pin.name, cover: pin.cover)
    }

    func trackPage(_ id: String) async throws -> (Track, AlbumPage?) {
        guard let core else { throw MonoError.notFound }
        let p = try await core.trackPage(id: id)
        let album = p.album.map { AlbumPage(album: Album($0.album), tracks: $0.tracks.map(Track.init), copyright: $0.copyright) }
        return (Track(p.track), album)
    }

    static func link(_ kind: String, _ id: String) -> URL {
        URL(string: shareUrl(kind: kind, id: id)) ?? URL(string: "https://monochrome.st")!
    }
}

extension Router {
    @discardableResult
    func openLink(_ text: String) -> Bool {
        guard let target = parseLink(input: text) else { return false }
        switch target {
        case .album(let id): open(.album(id))
        case .artist(let id): open(.artist(id))
        case .track(let id): open(.track(id))
        case .playlist(let id), .userPlaylist(let id): open(.playlist(id))
        case .mix(let id): open(.mix(id))
        case .user(let name): open(.profile(name))
        case .join(let code): invite = Invite(id: code)
        }
        return true
    }
}

extension PlayerEngine {
    func unblocked(from start: Int, step: Int, wrap: Bool) -> Int? {
        guard !items.isEmpty else { return nil }
        var i = start
        for _ in items.indices {
            i += step
            if i < 0 || i >= items.count {
                guard wrap else { return nil }
                i = (i + items.count) % items.count
            }
            if !MenuStore.shared.hides(items[i].track) { return i }
        }
        return nil
    }
}
