import Foundation
import MonochromeCore

typealias ImportFormat = MonochromeCore.ImportFormat
typealias ImportEntry = MonochromeCore.ImportEntry
typealias ParsedPlaylist = MonochromeCore.ParsedPlaylist
typealias PlaylistLink = MonochromeCore.PlaylistLink
typealias PlaylistSort = MonochromeCore.PlaylistSort

struct LinkedList {
    let title: String
    let tracks: [Track]
    let missing: [ImportEntry]
    let link: PlaylistLink
    let partial: Int?
}

struct PlaylistIO: @unchecked Sendable {
    fileprivate let core: MonoCore

    static func format(for fileName: String) -> ImportFormat? { detectImportFormat(fileName: fileName) }

    static func parse(_ format: ImportFormat, text: String) throws -> ParsedPlaylist {
        do { return try parsePlaylist(format: format, text: text) } catch let e as CoreError { throw MonoError(e) }
    }

    static func order(_ tracks: [SavedTrack], sort: PlaylistSort, query: String) -> [Int] {
        playlistTrackOrder(tracks: tracks.map(MonochromeCore.SavedTrack.init), sort: sort, query: query).map(Int.init)
    }

    static func filter(_ tracks: [Track], query: String) -> [Int] {
        filterTracks(tracks: tracks.map(MonochromeCore.Track.init), query: query).map(Int.init)
    }

    static func missingText(_ name: String, _ entries: [ImportEntry]) -> String {
        missingTracksHeader(name) + "\n\n" + entries.map { $0.artist.isEmpty ? $0.title : "\($0.artist) - \($0.title)" }.joined(separator: "\n")
    }
    static func missingCSV(_ entries: [ImportEntry]) -> String { missingTracksCsv(entries: entries) }
    static func missingFileName(_ name: String) -> String { missingTracksFileName(name: name) }
    static func fileName(_ name: String, ext: String) -> String { exportFileName(name: name, ext: ext) }

    func importTracks(_ playlist: ParsedPlaylist, strictAlbum: Bool, progress: @escaping @Sendable (Int, Int, String, String) -> Void) async throws -> (tracks: [Track], playlists: [ImportedList], missing: [ImportEntry]) {
        do {
            let r = try await core.importPlaylist(playlist: playlist, strictAlbum: strictAlbum, listener: ProgressBridge(progress))
            return (r.tracks.map(Track.init), r.playlists.map { ImportedList(name: $0.name, tracks: $0.tracks.map(Track.init)) }, r.missing)
        } catch let e as CoreError { throw MonoError(e) }
    }

    func importLink(_ url: String, progress: @escaping @Sendable (Int, Int, String, String) -> Void) async throws -> LinkedList {
        do {
            let r = try await core.importPlaylistLink(url: url, listener: ProgressBridge(progress))
            return LinkedList(title: r.title, tracks: r.tracks.map(Track.init), missing: r.missing, link: r.link, partial: r.partial.map(Int.init))
        } catch let e as CoreError { throw MonoError(e) }
    }

    func createLinked(name: String, description: String, isPublic: Bool, list: LinkedList) -> UserPlaylist {
        UserPlaylist(core.createLinkedPlaylist(name: name, tracks: list.tracks.map(MonochromeCore.Track.init), description: description, isPublic: isPublic, link: list.link))
    }

    func checkLink(_ id: String, manual: Bool) async throws -> (added: Int, missing: [ImportEntry]) {
        do {
            let r = try await core.checkPlaylistLink(id: id, manual: manual)
            return (Int(r.added), r.missing)
        } catch let e as CoreError { throw MonoError(e) }
    }

    func stopLink(_ id: String) { core.stopPlaylistLink(id: id) }

    func export(_ playlist: UserPlaylist, json: Bool) async throws -> String {
        let p = MonochromeCore.UserPlaylist(playlist)
        do {
            return json ? try await core.exportPlaylistJson(playlist: p) : try await core.exportPlaylistCsv(playlist: p)
        } catch let e as CoreError { throw MonoError(e) }
    }

    func sort(_ id: String) -> PlaylistSort { core.playlistSort(id: id) }
    func setSort(_ id: String, _ sort: PlaylistSort) { core.setPlaylistSort(id: id, sort: sort) }
}

extension MonoData {
    var playlistIO: PlaylistIO? { (self as? CoreData).map { PlaylistIO(core: $0.core) } }
}

extension PlaylistLink {
    var serviceName: String { linkServiceName(service: service) }
}

extension PlaylistSort {
    static let all: [PlaylistSort] = [.custom, .addedNewest, .addedOldest, .title, .artist, .album]

    var label: String {
        switch self {
        case .custom: String(localized: "Playlist Order")
        case .addedNewest: String(localized: "Date Added (Newest)")
        case .addedOldest: String(localized: "Date Added (Oldest)")
        case .title: String(localized: "Title (A-Z)")
        case .artist: String(localized: "Artist (A-Z)")
        case .album: String(localized: "Album (A-Z)")
        }
    }
}

extension ImportFormat {
    var label: String {
        switch self {
        case .csv: "CSV"
        case .jspf: "JSPF"
        case .xspf: "XSPF"
        case .xml: "XML"
        case .m3u: "M3U"
        }
    }
}

extension MonoError {
    init(_ e: CoreError) {
        switch e {
        case .SessionRequired: self = .session
        case .Api(let m), .Network(let m), .Malformed(let m), .Internal(let m): self = .server(m)
        }
    }
}

private final class ProgressBridge: ImportProgressListener, @unchecked Sendable {
    let f: @Sendable (Int, Int, String, String) -> Void
    init(_ f: @escaping @Sendable (Int, Int, String, String) -> Void) { self.f = f }
    func onProgress(current: UInt32, total: UInt32, title: String, artist: String) { f(Int(current), Int(total), title, artist) }
}

private extension MonochromeCore.UserPlaylist {
    init(_ p: UserPlaylist) {
        self.init(
            id: p.id, name: p.name, tracks: p.tracks.map(MonochromeCore.SavedTrack.init), cover: p.cover, description: p.description ?? "",
            createdAt: Int64((p.createdAt.timeIntervalSince1970 * 1000).rounded()), updatedAt: Int64((p.updatedAt.timeIntervalSince1970 * 1000).rounded()), isPublic: p.isPublic
        )
    }
}
