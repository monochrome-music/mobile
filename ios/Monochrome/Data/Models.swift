import Foundation
import struct MonochromeCore.SharedInfo
import struct MonochromeCore.SmartRules

struct ArtistRef: Codable, Hashable, Sendable {
    var id: String
    var name: String
}

struct Track: Codable, Hashable, Identifiable, Sendable {
    var id: String
    var title: String
    var artists: [ArtistRef]
    var albumId: String?
    var albumTitle: String?
    var artwork: String?
    var durationMs: Int64
    var explicit: Bool = false
    var trackNumber: Int?
    var discNumber: Int?
    var playable: Bool = true
    var isrc: String?
    var releaseDate: String?

    var artistLine: String {
        artists.isEmpty ? String(localized: "Unknown artist") : artists.map(\.name).joined(separator: ", ")
    }
}

struct Album: Codable, Hashable, Identifiable, Sendable {
    var id: String
    var title: String
    var artists: [ArtistRef]
    var artwork: String?
    var releaseDate: String?
    var type: String?
    var explicit: Bool = false
    var label: String?
    var trackCount: Int?

    var artistLine: String { artists.isEmpty ? String(localized: "Unknown artist") : artists.map(\.name).joined(separator: ", ") }
    var year: String? { releaseDate.map { String($0.prefix(4)) } }
    var isPlainAlbum: Bool {
        !["SINGLE", "EP", "COMPILATION"].contains(type?.uppercased() ?? "")
    }
    var typeLabel: String {
        switch type?.uppercased() {
        case "SINGLE": String(localized: "Single")
        case "EP": String(localized: "EP")
        case "COMPILATION": String(localized: "Compilation")
        default: String(localized: "Album")
        }
    }
}

struct Artist: Codable, Hashable, Identifiable, Sendable {
    var id: String
    var name: String
    var avatar: String?
}

struct AlbumPage: Sendable {
    var album: Album
    var tracks: [Track]
    var copyright: String?
    var totalDurationMs: Int64 { tracks.reduce(0) { $0 + $1.durationMs } }
}

struct ArtistPage: Sendable {
    var artist: Artist
    var banner: String?
    var topTracks: [Track]
    var albums: [Album]
    var singles: [Album]
    var compilations: [Album]
    var partial = false
}

enum TopResult: Sendable {
    case artist(Artist)
    case album(Album)
    case track(Track)
}

struct SearchResults: Sendable {
    var top: TopResult?
    var tracks: [Track]
    var albums: [Album]
    var artists: [Artist]
    var isEmpty: Bool { top == nil && tracks.isEmpty && albums.isEmpty && artists.isEmpty }
}

enum StreamQuality: String, Codable, CaseIterable, Sendable {
    case lossless, high, low

    var label: String {
        switch self {
        case .lossless: String(localized: "Lossless")
        case .high: String(localized: "High")
        case .low: String(localized: "Data saver")
        }
    }

    var detail: String {
        switch self {
        case .lossless: String(localized: "FLAC, up to 24-bit")
        case .high: String(localized: "Compressed, about 320 kbps")
        case .low: String(localized: "Compressed, lower bitrate")
        }
    }
}

struct LyricWord: Hashable, Sendable {
    var startMs: Int64
    var endMs: Int64
    var text: String
}

struct LyricLine: Hashable, Sendable {
    var timeMs: Int64
    var text: String
    var endMs: Int64 = 0
    var words: [LyricWord] = []
    var background: [LyricWord] = []
    var alignEnd: Bool = false
    var translation: String? = nil
    var romanized: String? = nil
}

struct Lyrics: Sendable {
    var synced: [LyricLine]?
    var plain: String?
    var instrumental: Bool = false
    var plainLines: [LyricLine] = []
    var source: String? = nil
    var wordSynced: Bool { synced?.contains { !$0.words.isEmpty } ?? false }
}

struct StreamInfo: Sendable {
    var url: URL
    var format: String
    var source: String
    var lossless: Bool
    var bitrate: Int?
    var quality: StreamQuality
    var excluded: Int = 0
    var choice: SourceChoice?
    var resolvedAt: Int64 = 0
    var isLocal: Bool { url.isFileURL }
}

enum SourceChoice: String, Sendable, CaseIterable {
    case automatic, source1, source2, source3
}

struct SourceOption: Identifiable, Sendable {
    var choice: SourceChoice
    var detail: String?
    var unavailable: Bool
    var id: SourceChoice { choice }
}

struct AudioProbe: Sendable, Equatable {
    var codec: String
    var lossless: Bool
    var sampleRate: Int?
    var bitDepth: Int?
    var channels: Int?
    var bitrate: Int?
}

struct Genre: Hashable, Identifiable, Sendable {
    var id: String
    var name: String
}

struct ExploreFeed: Sendable {
    var newReleases: [Album]
    var trendingTracks: [Track]
    var trendingAlbums: [Album]
}

enum ItemKind: String, Codable, Sendable {
    case album, artist, playlist, mix
}

struct ItemRef: Codable, Hashable, Identifiable, Sendable {
    var kind: ItemKind
    var id: String
    var title: String
    var subtitle: String?
    var artwork: String?
    var at: Date = .now
    var count: Int?
    var owner: String?
}

struct SavedTrack: Codable, Hashable, Sendable {
    var track: Track
    var addedAt: Date = .now
}

struct UserPlaylist: Hashable, Identifiable, Sendable {
    var id: String
    var name: String
    var tracks: [SavedTrack]
    var cover: String?
    var description: String?
    var createdAt: Date
    var updatedAt: Date
    var isPublic: Bool = false
    var smart: SmartRules?
    var shared: SharedInfo?
    var link: PlaylistLink?

    var images: [String] {
        var seen = Set<String>()
        return tracks.compactMap(\.track.artwork).filter { seen.insert($0).inserted }.prefix(4).map { $0 }
    }
    var durationMs: Int64 { tracks.reduce(0) { $0 + $1.track.durationMs } }
}

struct UserFolder: Codable, Hashable, Identifiable, Sendable {
    var id: String
    var name: String
    var playlists: [String]
    var cover: String?
    var createdAt: Date
    var updatedAt: Date
    var kind: String? = nil
    var albums: [String] = []

    var isAlbums: Bool { kind == "album" }
}

struct AccountUser: Codable, Hashable, Sendable {
    var id: String
    var email: String
    var name: String?
    var image: String?
}

struct Profile: Codable, Hashable, Sendable {
    var username: String?
    var displayName: String?
    var avatarUrl: String?
    var about: String?
    var website: String?
    var banner: String? = nil
    var status: String? = nil
    var lastfmUsername: String? = nil
    var favoriteAlbums: [FavoriteAlbum] = []
    var publicPlaylists = true
    var publicLastfm = true
}

enum MonoError: LocalizedError, Sendable {
    case network
    case notFound
    case unavailable
    case session
    case offline
    case server(String)

    var errorDescription: String? {
        switch self {
        case .network: String(localized: "Connection problem")
        case .notFound: String(localized: "Not found")
        case .unavailable: String(localized: "Stream unavailable")
        case .session: String(localized: "Playback session expired")
        case .offline: String(localized: "Not downloaded")
        case .server(let m): coreText(m)
        }
    }
}
