import Foundation
import class MonochromeCore.SharedPlaylists
import struct MonochromeCore.SmartRules

struct Dated<Value: Codable & Hashable & Sendable>: Codable, Hashable, Sendable {
    var value: Value
    var at: Date = .now
}

struct LibraryContent: Sendable {
    var liked: [Dated<Track>] = []
    var albums: [Dated<Album>] = []
    var artists: [Dated<Artist>] = []
    var history: [Dated<Track>] = []
    var searches: [String] = []
    var recents: [ItemRef] = []
    var saved: [ItemRef] = []
    var quality: StreamQuality = .lossless
    var autoplay: Bool = true
}

struct PlaylistsContent: Sendable {
    var playlists: [UserPlaylist] = []
    var folders: [UserFolder] = []
    var pinned: [String] = []
}

struct LibrarySnapshot: Sendable {
    var liked: [Dated<Track>] = []
    var albums: [Dated<Album>] = []
    var artists: [Dated<Artist>] = []
    var history: [Dated<Track>] = []
    var searches: [String] = []
    var recents: [ItemRef] = []
    var saved: [ItemRef] = []
    var playlists: [UserPlaylist] = []
    var folders: [UserFolder] = []
    var pinned: [String] = []
    var quality: StreamQuality = .lossless
    var autoplay: Bool = true
}

struct HomeContent: Sendable {
    var songs = Shelf<Track>()
    var albums = Shelf<Album>()
    var artists = Shelf<Artist>()
    var genres: [Genre] = []
    var explore: [String: ExploreShelves] = [:]
    var revision: UInt64 = 0
}

struct AccountContent: Sendable {
    var user: AccountUser?
    var profile: Profile?
}

struct SyncStatus: Sendable {
    var syncing = false
    var lastSynced: Date?
    var error: String?
}

enum ChallengeStatus: Sendable { case none, running, interactive, failed }

enum DownloadState: Sendable, Hashable {
    case queued
    case running
    case done
    case failed(String)
}

struct DownloadEntry: Sendable, Hashable, Identifiable {
    var track: Track
    var state: DownloadState
    var quality: StreamQuality
    var bytes: Int64 = 0
    var addedAt: Date = .now
    var id: String { track.id }
}

struct DownloadsContent: Sendable {
    var entries: [DownloadEntry] = []
    var usedBytes: Int64 = 0
    var offline = false
    var quality: StreamQuality?
    var downloadLiked = false
    var revision: UInt64 = 0
}

struct DownloadProgress: Sendable, Hashable {
    var trackId: String
    var received: Int64
    var total: Int64
    var fraction: Double { total > 0 ? min(1, Double(received) / Double(total)) : 0 }
}

enum DownloadCommand: Sendable {
    case add([Track])
    case cancel([String])
    case remove([String])
    case removeAll
    case retry([String])
    case setOffline(Bool)
    case setQuality(StreamQuality?)
    case setDownloadLiked(Bool)
}

enum AuthEvent: Sendable, Equatable {
    case signedIn(restored: Bool)
    case signedOut(expired: Bool)
    case profileUpdated
}

enum CoreEvent: Sendable {
    case library(LibraryContent, UInt64)
    case playlists(PlaylistsContent, UInt64)
    case account(AccountContent)
    case accountMessage(String)
    case sync(SyncStatus)
    case apiRoot(String?)
    case home(HomeContent)
    case challenge(ChallengeStatus)
    case downloads(DownloadsContent)
    case downloadProgress(DownloadProgress)
    case auth(AuthEvent, AccountContent)
    case customCovers(CustomCoverMap)
    case sourceUnavailable(String, SourceChoice)
}

enum LibraryCommand: Sendable {
    case toggleLike(Track)
    case setLiked([Track], Bool)
    case toggleAlbum(Album)
    case toggleArtist(Artist)
    case recordPlay(Track)
    case recordSearch(String)
    case removeSearch(String)
    case clearSearches
    case recordRecent(ItemRef)
    case clearRecents
    case clearHistory
    case setQuality(StreamQuality)
    case setAutoplay(Bool)
    case updatePlaylist(id: String, name: String, description: String, cover: String?, isPublic: Bool)
    case setPublic(String, Bool)
    case deletePlaylist(String)
    case removeTrack(String, String, Int)
    case setOrder(String, [SavedTrack])
    case togglePin(String)
    case updateFolder(id: String, name: String, cover: String?)
    case deleteFolder(String)
    case moveToFolder(String, String?)
    case addToFolder(String, [String])
    case setFolderAlbums(String, [String])
}

enum HomeCommand: Sendable {
    case ensure, refreshSongs, refreshAlbums, refreshArtists, ensureGenres
    case ensureExplore(String, force: Bool)
}

struct ImportedList: Sendable {
    let name: String
    let tracks: [Track]
}

enum LyricsFile: Sendable { case ttml, lrc, plain }

protocol MonoData: AnyObject, Sendable {
    func connect(_ sink: @escaping @MainActor @Sendable (CoreEvent) -> Void)

    func library() -> (LibraryContent, UInt64)
    func playlists() -> (PlaylistsContent, UInt64)
    func perform(_ command: LibraryCommand)
    func createPlaylist(name: String, tracks: [Track], description: String, cover: String?, isPublic: Bool) -> UserPlaylist
    func createPlaylists(_ lists: [ImportedList], description: String, isPublic: Bool) -> [UserPlaylist]
    func createFolder(name: String, cover: String?, albums: Bool) -> UserFolder
    func addTracks(_ tracks: [Track], to playlistId: String) -> Int
    var shared: SharedPlaylists { get }
    func smartCount(_ rules: SmartRules) async -> Int?
    func createSmart(name: String, rules: SmartRules) async -> UserPlaylist
    func editSmart(_ id: String, name: String, rules: SmartRules) async
    func refreshSmart(_ id: String) async
    func playback(_ track: Track?, session: String, playing: Bool)
    func playbackEnded()

    func search(_ query: String) async throws -> SearchResults
    func album(_ id: String) async throws -> AlbumPage
    func artist(_ id: String) async throws -> ArtistPage
    func lyrics(for track: Track) async -> Lyrics
    func translatedLyrics(for track: Track) async -> Lyrics
    func romanizedLyrics(for track: Track) async -> Lyrics
    func lyricsOffset(trackId: String) -> Int64
    func setLyricsOffset(_ ms: Int64, trackId: String)
    func exportLyrics(for track: Track, as file: LyricsFile) -> (filename: String, content: String)?
    func lyricsSources(for track: Track) async -> [LyricsChoice]
    func useLyricsSource(_ index: UInt32, trackId: String) -> Lyrics?
    func lyricsProviders() -> [LyricsSourcePref]
    func setLyricsProviders(_ providers: [LyricsSourcePref])
    func similar(to seeds: [Track], excluding: Set<String>, limit: Int) async -> [Track]
    func radioBatch(seeds: [Track], queue: [String], limit: Int) async -> [Track]
    func radioSeeds(kind: ItemKind, id: String) async throws -> [Track]
    func mix(_ id: String, title: String?, subtitle: String?) async throws -> MixPage
    func publicPlaylist(_ id: String) async throws -> UserPlaylist

    func resolveStream(trackId: String, quality: StreamQuality) async throws -> StreamInfo
    func probe(_ stream: StreamInfo, trackId: String) async -> AudioProbe?
    func reportStream(trackId: String, ok: Bool)
    func canChooseSource(trackId: String) -> Bool
    func sourceChoice(trackId: String) -> SourceChoice
    func setSourceChoice(_ choice: SourceChoice, for track: Track)
    func sourceOptions(trackId: String, quality: StreamQuality) -> [SourceOption]

    var challengeURL: URL { get }
    func challenge() -> ChallengeStatus
    func challengeProgress(interactive: Bool)
    func challengeToken(_ token: String)
    func challengeFailed()
    func retryChallenge()
    func dismissChallenge()
    func ensureSession(quiet: Bool) async
    func sessionFresh() -> Bool

    func home() -> HomeContent
    func perform(_ command: HomeCommand)

    func apiRoot() -> String?
    func setAPIRoot(_ root: String?)
    func normalizeAPIRoot(_ input: String) -> String?
    func validateAPI(_ root: String) async -> Bool

    func account() -> AccountContent
    func signIn(email: String, password: String) async throws
    func signUp(email: String, password: String) async throws -> Bool
    func requestPasswordReset(email: String) async throws
    func socialSignInURL(provider: String) async throws -> URL
    func handleCallback(_ url: URL) -> Bool
    func refreshAccount() async
    func signOut() async
    func updateProfile(_ fields: [String: String]) async throws
    func usernameTaken(_ username: String) async throws -> Bool
    func saveProfile(_ profile: Profile) async throws
    func publicProfile(_ username: String) async throws -> PublicProfile?
    func lastfmStats(_ username: String) async -> LastfmStats
    func lastfmTarget(_ kind: LastfmKind, name: String, artist: String?) async throws -> LastfmTarget

    func setSaved(_ item: ItemRef, saved: Bool)

    func downloads() -> DownloadsContent
    func perform(_ command: DownloadCommand)
    func localFile(trackId: String) -> URL?

    func syncStatus() -> SyncStatus
    func syncNow()
    func refreshIfStale()
    func clearCloud(alsoLocal: Bool) async throws
}
