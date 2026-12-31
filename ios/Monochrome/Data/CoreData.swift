import Foundation
import MonochromeCore
import os

final class CoreData: MonoData, @unchecked Sendable {
    let core: MonoCore
    private let bridge: CoreBridge

    init() {
        let dir = URL.applicationSupportDirectory.appending(path: "core", directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0"
        bridge = CoreBridge()
        core = MonoCore(
            config: CoreConfig(dataDir: dir.path, userAgent: "Monochrome-iOS/\(version)", lyricsUserAgent: nil),
            storage: KeychainStorage(), challenge: bridge, listener: bridge
        )
        let c = core
        Net.install { url, range in
            let r = try await c.fetch(url: url.absoluteString, range: range)
            return NetResponse(status: Int(r.status), contentType: r.contentType, contentRange: r.contentRange, contentLength: r.contentLength.map(Int64.init), body: r.body)
        }
        let saved = core.downloads()
        ImagePipeline.offlineCopy.withLock { $0 = { saved.artworkPath(url: $0) } }
        if let probe = URL(string: core.apiRoot() + "/") {
            Task.detached(priority: .utility) { await Net.probe(probe) }
        }
    }

    func connect(_ sink: @escaping @MainActor @Sendable (CoreEvent) -> Void) {
        bridge.sink.withLock { $0 = sink }
    }

    func library() -> (LibraryContent, UInt64) {
        let lib = core.library()
        return (LibraryContent(lib.state()), lib.revision())
    }

    func setSaved(_ item: ItemRef, saved: Bool) {
        let lib = core.library()
        guard lib.isSaved(kind: item.kind.rawValue, id: item.id) != saved else { return }
        _ = lib.toggleSaved(item: MonochromeCore.ItemRef(item))
    }

    func downloads() -> DownloadsContent {
        let d = core.downloads()
        return DownloadsContent(d.state(), revision: d.revision())
    }

    func perform(_ command: DownloadCommand) {
        let d = core.downloads()
        switch command {
        case .add(let tracks): d.download(tracks: tracks.map(MonochromeCore.Track.init))
        case .cancel(let ids): d.cancel(trackIds: ids)
        case .remove(let ids): d.remove(trackIds: ids)
        case .removeAll: d.removeAll()
        case .retry(let ids):
            let set = Set(ids)
            d.download(tracks: d.state().items.filter { set.contains($0.track.id) }.map(\.track))
        case .setOffline(let on):
            UserDefaults.standard.set(on, forKey: DownloadsContent.offlineKey)
            bridge.emit(.downloads(downloads()))
        case .setQuality(let q): d.setQuality(quality: q.map(MonochromeCore.StreamQuality.init))
        case .setDownloadLiked(let on): d.setDownloadLiked(on: on)
        }
    }

    func localFile(trackId: String) -> URL? {
        core.downloads().localPath(trackId: trackId).map { URL(filePath: $0) }
    }

    func playlists() -> (PlaylistsContent, UInt64) {
        let p = core.playlists()
        return (PlaylistsContent(p.state()), p.revision())
    }

    func perform(_ command: LibraryCommand) {
        let lib = core.library()
        let pl = core.playlists()
        switch command {
        case .toggleLike(let t): lib.toggleLike(track: .init(t))
        case let .setLiked(tracks, on): lib.setLiked(tracks: tracks.map(MonochromeCore.Track.init), liked: on)
        case .toggleAlbum(let a): lib.toggleAlbum(album: .init(a))
        case .toggleArtist(let a): lib.toggleArtist(artist: .init(a))
        case .recordPlay(let t): lib.recordPlay(track: .init(t))
        case .recordSearch(let q): lib.recordSearch(query: q)
        case .removeSearch(let q): lib.removeSearch(query: q)
        case .clearSearches: lib.clearSearches()
        case .recordRecent(let r): lib.recordRecent(kind: r.kind.rawValue, id: r.id, title: r.title, subtitle: r.subtitle ?? "", artwork: r.artwork)
        case .clearRecents: lib.clearRecents()
        case .clearHistory: lib.clearHistory()
        case .setQuality(let q): lib.setQuality(quality: .init(q))
        case .setAutoplay(let on): lib.setAutoplay(on: on)
        case let .updatePlaylist(id, name, description, cover, isPublic):
            pl.updatePlaylist(id: id, name: name, description: description, cover: cover, isPublic: isPublic)
        case .setPublic(let id, let on): pl.setPublic(id: id, isPublic: on)
        case .deletePlaylist(let id): pl.delete(id: id)
        case .removeTrack(let id, let track, let i): pl.removeTrack(id: id, trackId: track, index: Int32(i))
        case .setOrder(let id, let tracks): pl.setOrder(id: id, tracks: tracks.map(MonochromeCore.SavedTrack.init))
        case .togglePin(let id): pl.togglePin(id: id)
        case let .updateFolder(id, name, cover): pl.updateFolder(id: id, name: name, cover: cover)
        case .deleteFolder(let id): pl.deleteFolder(id: id)
        case .moveToFolder(let p, let f): pl.moveToFolder(playlistId: p, folderId: f)
        case .addToFolder(let f, let ids): pl.addToFolder(folderId: f, playlistIds: ids)
        case .setFolderAlbums(let f, let ids): pl.setFolderAlbums(folderId: f, albumIds: ids)
        }
    }

    func createPlaylist(name: String, tracks: [Track], description: String, cover: String?, isPublic: Bool) -> UserPlaylist {
        UserPlaylist(core.playlists().create(name: name, tracks: tracks.map(MonochromeCore.Track.init), description: description, cover: cover, isPublic: isPublic))
    }

    func createPlaylists(_ lists: [ImportedList], description: String, isPublic: Bool) -> [UserPlaylist] {
        core.playlists().createMany(
            playlists: lists.map { ImportedPlaylist(name: $0.name, tracks: $0.tracks.map(MonochromeCore.Track.init)) },
            description: description, isPublic: isPublic
        ).map(UserPlaylist.init)
    }

    func createFolder(name: String, cover: String?, albums: Bool) -> UserFolder {
        UserFolder(albums ? core.playlists().createAlbumFolder(name: name, cover: cover) : core.playlists().createFolder(name: name, cover: cover))
    }

    func addTracks(_ tracks: [Track], to playlistId: String) -> Int {
        Int(core.playlists().addTracks(id: playlistId, tracks: tracks.map(MonochromeCore.Track.init)))
    }

    var shared: SharedPlaylists { core.shared() }

    func smartCount(_ rules: SmartRules) async -> Int? {
        let smart = core.smart()
        return await Task.detached { smart.count(rules: rules).map(Int.init) }.value
    }

    func createSmart(name: String, rules: SmartRules) async -> UserPlaylist {
        let smart = core.smart()
        return await Task.detached { UserPlaylist(smart.create(name: name, rules: rules)) }.value
    }

    func editSmart(_ id: String, name: String, rules: SmartRules) async {
        let smart = core.smart()
        await Task.detached { smart.edit(id: id, name: name, rules: rules) }.value
    }

    func refreshSmart(_ id: String) async {
        let smart = core.smart()
        await Task.detached { smart.refresh(id: id) }.value
    }

    func playback(_ track: Track?, session: String, playing: Bool) {
        core.smart().playback(track: track.map(MonochromeCore.Track.init), session: session, playing: playing)
    }

    func playbackEnded() { core.smart().ended() }

    func search(_ query: String) async throws -> SearchResults {
        let r = try await mapped { try await self.core.catalog().search(query: query) }
        return SearchResults(top: r.top.map(TopResult.init), tracks: r.tracks.map(Track.init), albums: r.albums.map(Album.init), artists: r.artists.map(Artist.init))
    }

    func album(_ id: String) async throws -> AlbumPage {
        let p = try await mapped { try await self.core.catalog().album(id: id) }
        return AlbumPage(album: Album(p.album), tracks: p.tracks.map(Track.init), copyright: p.copyright)
    }

    func artist(_ id: String) async throws -> ArtistPage {
        let p = try await mapped { try await self.core.catalog().artist(id: id) }
        return ArtistPage(
            artist: Artist(p.artist), banner: p.banner, topTracks: p.topTracks.map(Track.init),
            albums: p.albums.map(Album.init), singles: p.singles.map(Album.init), compilations: p.compilations.map(Album.init), partial: p.partial
        )
    }

    func lyrics(for track: Track) async -> Lyrics {
        Lyrics(await core.lyrics().get(track: .init(track)))
    }

    func similar(to seeds: [Track], excluding: Set<String>, limit: Int) async -> [Track] {
        await core.recommendations()
            .similarTo(seeds: seeds.map(MonochromeCore.Track.init), exclude: Array(excluding), limit: UInt32(limit), listener: nil)
            .map(Track.init)
    }

    func publicPlaylist(_ id: String) async throws -> UserPlaylist {
        guard let p = try await mapped({ try await self.core.sync().publicPlaylist(id: id) }) else { throw MonoError.notFound }
        return UserPlaylist(p)
    }

    func resolveStream(trackId: String, quality: StreamQuality) async throws -> StreamInfo {
        let param = qualityInfo(quality: .init(quality)).param
        let info = try await mapped { try await self.core.streams().resolve(trackId: trackId, quality: param) }
        guard let s = StreamInfo(info) else { throw MonoError.unavailable }
        return s
    }

    func probe(_ stream: StreamInfo, trackId: String) async -> AudioProbe? {
        let streams = core.streams()
        let param = qualityInfo(quality: .init(stream.quality)).param
        if let saved = streams.saved(trackId: trackId, quality: param) { return AudioProbe(saved) }
        guard let p = await streams.probe(info: .init(stream)) else { return nil }
        streams.save(trackId: trackId, quality: param, probe: p)
        return AudioProbe(p)
    }

    func reportStream(trackId: String, ok: Bool) {
        core.streams().report(trackId: trackId, ok: ok)
    }

    func canChooseSource(trackId: String) -> Bool { core.streams().canChooseSource(trackId: trackId) }

    func sourceChoice(trackId: String) -> SourceChoice { SourceChoice(core.streams().sourceChoice(trackId: trackId)) }

    func setSourceChoice(_ choice: SourceChoice, for track: Track) {
        core.streams().setSourceChoice(trackId: track.id, title: track.title, choice: .init(choice))
    }

    func sourceOptions(trackId: String, quality: StreamQuality) -> [SourceOption] {
        core.streams().sourceOptions(trackId: trackId, quality: qualityInfo(quality: .init(quality)).param)
            .map { SourceOption(choice: SourceChoice($0.choice), detail: $0.detail, unavailable: $0.unavailable) }
    }

    var challengeURL: URL { URL(string: core.session().challengeUrl()) ?? URL(string: "https://monochrome.st/challenge")! }
    func challenge() -> ChallengeStatus { ChallengeStatus(core.session().challenge()) }
    func challengeProgress(interactive: Bool) { core.session().onChallengeState(interactive: interactive) }
    func challengeToken(_ token: String) { core.session().onToken(token: token) }
    func challengeFailed() { core.session().onChallengeError() }
    func retryChallenge() { core.session().retry() }
    func dismissChallenge() { core.session().dismissFailure() }
    func ensureSession(quiet: Bool) async { _ = await core.session().ensure(quiet: quiet) }
    func sessionFresh() -> Bool { core.session().isFresh() }

    func home() -> HomeContent { HomeContent(core.home().state()) }

    func perform(_ command: HomeCommand) {
        let h = core.home()
        switch command {
        case .ensure: h.ensure()
        case .refreshSongs: h.refreshSongs()
        case .refreshAlbums: h.refreshAlbums()
        case .refreshArtists: h.refreshArtists()
        case .ensureGenres: h.ensureGenres()
        case .ensureExplore(let g, let force): h.ensureExplore(genre: Int32(g) ?? 0, force: force)
        }
    }

    func apiRoot() -> String? { core.isDefaultApiRoot() ? nil : core.apiRoot() }

    func setAPIRoot(_ root: String?) {
        core.setApiRoot(root: root.flatMap { $0 == defaultApiRoot() ? nil : $0 })
    }

    func normalizeAPIRoot(_ input: String) -> String? { normalizeApiRoot(input: input) }

    func validateAPI(_ root: String) async -> Bool {
        guard var c = URLComponents(string: root + "/catalog/search") else { return false }
        c.queryItems = [URLQueryItem(name: "q", value: "test")]
        guard let url = c.url else { return false }
        var req = URLRequest(url: url, timeoutInterval: 15)
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        guard let (body, resp) = try? await URLSession.shared.data(for: req),
              (resp as? HTTPURLResponse).map({ (200..<300).contains($0.statusCode) }) == true
        else { return false }
        return String(decoding: body.prefix(64), as: UTF8.self).drop { $0.isWhitespace }.hasPrefix("{")
    }

    func account() -> AccountContent { AccountContent(core.account().state()) }

    func signIn(email: String, password: String) async throws {
        try await mapped { try await self.core.account().signIn(email: email, password: password) }
    }

    func signUp(email: String, password: String) async throws -> Bool {
        try await mapped { try await self.core.account().signUp(email: email, password: password) }
    }

    func requestPasswordReset(email: String) async throws {
        try await mapped { try await self.core.account().requestPasswordReset(email: email) }
    }

    func socialSignInURL(provider: String) async throws -> URL {
        let s = try await mapped { try await self.core.account().socialSignInUrl(provider: provider) }
        guard let url = URL(string: s) else { throw MonoError.server(String(localized: "Couldn't start sign-in")) }
        return url
    }

    func handleCallback(_ url: URL) -> Bool { core.account().handleCallback(uri: url.absoluteString) }
    func refreshAccount() async { await core.account().refresh() }
    func signOut() async { await core.account().signOut() }

    func updateProfile(_ fields: [String: String]) async throws {
        try await mapped { try await self.core.account().updateProfile(fields: fields) }
    }

    func usernameTaken(_ username: String) async throws -> Bool {
        try await mapped { try await self.core.account().isUsernameTaken(username: username) }
    }

    func syncStatus() -> SyncStatus { SyncStatus(core.sync().status()) }
    func syncNow() { core.sync().syncNow() }
    func refreshIfStale() { core.sync().refreshIfStale() }

    func clearCloud(alsoLocal: Bool) async throws {
        try await mapped { try await self.core.sync().clearCloud(alsoLocal: alsoLocal) }
    }

    func mapped<T>(_ work: () async throws -> T) async throws -> T {
        do { return try await work() } catch let e as CoreError {
            switch e {
            case .SessionRequired: throw MonoError.session
            case .Api(let m), .Network(let m), .Malformed(let m), .Internal(let m): throw MonoError.server(m)
            }
        }
    }
}

private final class CoreBridge: ChallengeHandler, CoreListener, @unchecked Sendable {
    let sink = OSAllocatedUnfairLock<(@MainActor @Sendable (CoreEvent) -> Void)?>(initialState: nil)
    private let account = OSAllocatedUnfairLock(initialState: AccountContent())

    func emit(_ event: CoreEvent) {
        guard let f = sink.withLock({ $0 }) else { return }
        DispatchQueue.main.async { MainActor.assumeIsolated { f(event) } }
    }

    func onChallenge(state: ChallengeState) { emit(.challenge(ChallengeStatus(state))) }
    func onLibrary(state: LibraryState, revision: UInt64) { emit(.library(LibraryContent(state), revision)) }
    func onPlaylists(state: PlaylistsState, revision: UInt64) { emit(.playlists(PlaylistsContent(state), revision)) }
    func onAccount(state: AccountState) {
        let content = AccountContent(state)
        account.withLock { $0 = content }
        emit(.account(content))
    }
    func onAuthEvent(event: MonochromeCore.AuthEvent) {
        let c = account.withLock { $0 }
        switch event {
        case .signedIn(_, let restored): emit(.auth(.signedIn(restored: restored), c))
        case .signedOut(let expired): emit(.auth(.signedOut(expired: expired), c))
        case .profileUpdated: emit(.auth(.profileUpdated, c))
        }
    }
    func onDownloads(state: DownloadsState, revision: UInt64) { emit(.downloads(DownloadsContent(state, revision: revision))) }
    func onDownloadProgress(progress: MonochromeCore.DownloadProgress) {
        emit(.downloadProgress(DownloadProgress(trackId: progress.trackId, received: progress.bytes, total: progress.total)))
    }
    func onAccountMessage(message: String) { emit(.accountMessage(message)) }
    func onSyncStatus(status: MonochromeCore.SyncStatus) { emit(.sync(SyncStatus(status))) }
    func onApiRoot(root: String) { emit(.apiRoot(root == defaultApiRoot() ? nil : root)) }
    func onHome(state: HomeState) { emit(.home(HomeContent(state))) }
    func onCustomCovers(state: CustomCoversState) { emit(.customCovers(CustomCoverMap(state))) }
    func onSourceUnavailable(title: String, source: MonochromeCore.SourceChoice) { emit(.sourceUnavailable(title, SourceChoice(source))) }
}

private final class KeychainStorage: SecureStorage, @unchecked Sendable {
    func read(key: String) -> String? { Keychain.get(String.self, for: "core." + key) }
    func write(key: String, value: String?) { Keychain.set(value, for: "core." + key) }
}

private func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }
private func millis(_ d: Date) -> Int64 { Int64((d.timeIntervalSince1970 * 1000).rounded()) }

extension ArtistRef {
    init(_ a: MonochromeCore.ArtistRef) { self.init(id: a.id, name: a.name) }
}

extension MonochromeCore.ArtistRef {
    init(_ a: ArtistRef) { self.init(id: a.id, name: a.name) }
}

extension Track {
    init(_ t: MonochromeCore.Track) {
        self.init(
            id: t.id, title: t.title, artists: t.artists.map(ArtistRef.init), albumId: t.albumId, albumTitle: t.albumTitle,
            artwork: t.artwork, durationMs: t.durationMs, explicit: t.explicit, trackNumber: t.trackNumber.map(Int.init),
            discNumber: t.discNumber.map(Int.init), playable: t.playable, isrc: t.isrc, releaseDate: t.releaseDate
        )
    }
}

extension MonochromeCore.Track {
    init(_ t: Track) {
        self.init(
            id: t.id, title: t.title, artists: t.artists.map(MonochromeCore.ArtistRef.init), albumId: t.albumId, albumTitle: t.albumTitle,
            artwork: t.artwork, durationMs: t.durationMs, explicit: t.explicit, trackNumber: t.trackNumber.map(Int32.init),
            discNumber: t.discNumber.map(Int32.init), playable: t.playable, isrc: t.isrc, releaseDate: t.releaseDate
        )
    }
}

extension Album {
    init(_ a: MonochromeCore.Album) {
        self.init(
            id: a.id, title: a.title, artists: a.artists.map(ArtistRef.init), artwork: a.artwork, releaseDate: a.releaseDate,
            type: a.releaseType, explicit: a.explicit, label: a.label, trackCount: a.trackCount.map(Int.init)
        )
    }
}

extension MonochromeCore.Album {
    init(_ a: Album) {
        self.init(
            id: a.id, title: a.title, artists: a.artists.map(MonochromeCore.ArtistRef.init), artwork: a.artwork, releaseDate: a.releaseDate,
            releaseType: a.type, explicit: a.explicit, label: a.label, trackCount: a.trackCount.map(Int32.init)
        )
    }
}

extension Artist {
    init(_ a: MonochromeCore.Artist) { self.init(id: a.id, name: a.name, avatar: a.avatar) }
}

extension MonochromeCore.Artist {
    init(_ a: Artist) { self.init(id: a.id, name: a.name, avatar: a.avatar) }
}

extension TopResult {
    init(_ r: MonochromeCore.TopResult) {
        switch r {
        case .ofArtist(let a): self = .artist(Artist(a))
        case .ofAlbum(let a): self = .album(Album(a))
        case .ofTrack(let t): self = .track(Track(t))
        }
    }
}

extension SavedTrack {
    init(_ s: MonochromeCore.SavedTrack) { self.init(track: Track(s.track), addedAt: date(s.at)) }
}

extension MonochromeCore.SavedTrack {
    init(_ s: SavedTrack) { self.init(track: .init(s.track), at: millis(s.addedAt)) }
}

extension ItemRef {
    init(_ r: MonochromeCore.ItemRef) {
        self.init(
            kind: ItemKind(rawValue: r.kind) ?? .album, id: r.id, title: r.title, subtitle: r.subtitle.nilIfEmpty, artwork: r.artwork,
            at: date(r.at), count: r.count > 0 ? Int(r.count) : nil, owner: r.owner
        )
    }
}

extension MonochromeCore.ItemRef {
    init(_ r: ItemRef) {
        self.init(
            kind: r.kind.rawValue, id: r.id, title: r.title, subtitle: r.subtitle ?? "", artwork: r.artwork,
            at: millis(r.at), count: Int32(r.count ?? 0), owner: r.owner
        )
    }
}

extension DownloadsContent {
    static let offlineKey = "downloads.offline"

    init(_ s: DownloadsState, revision: UInt64) {
        self.init(
            entries: s.items.map(DownloadEntry.init), usedBytes: s.totalBytes,
            offline: UserDefaults.standard.bool(forKey: Self.offlineKey),
            quality: s.settings.quality.map(StreamQuality.init), downloadLiked: s.settings.liked, revision: revision
        )
    }
}

extension DownloadEntry {
    init(_ i: DownloadItem) {
        let state: DownloadState = switch i.state {
        case .queued: .queued
        case .downloading: .running
        case .completed: .done
        case .failed: .failed(i.error.map(coreText) ?? String(localized: "Download failed"))
        }
        self.init(track: Track(i.track), state: state, quality: StreamQuality(i.quality), bytes: i.bytes, addedAt: date(i.addedAt))
    }
}

extension UserPlaylist {
    init(_ p: MonochromeCore.UserPlaylist) {
        self.init(
            id: p.id, name: p.name, tracks: p.tracks.map(SavedTrack.init), cover: p.cover, description: p.description,
            createdAt: date(p.createdAt), updatedAt: date(p.updatedAt), isPublic: p.isPublic, smart: p.smart, shared: p.shared, link: p.link
        )
    }
}

extension UserFolder {
    init(_ f: MonochromeCore.UserFolder) {
        self.init(id: f.id, name: f.name, playlists: f.playlists, cover: f.cover, createdAt: date(f.createdAt), updatedAt: date(f.updatedAt), kind: f.kind, albums: f.albums)
    }
}

extension StreamQuality {
    init(_ q: MonochromeCore.StreamQuality) {
        switch q {
        case .lossless: self = .lossless
        case .high: self = .high
        case .low: self = .low
        }
    }
}

extension MonochromeCore.StreamQuality {
    init(_ q: StreamQuality) {
        switch q {
        case .lossless: self = .lossless
        case .high: self = .high
        case .low: self = .low
        }
    }
}

extension LibraryContent {
    init(_ s: LibraryState) {
        self.init(
            liked: s.liked.map { Dated(value: Track($0.track), at: date($0.at)) },
            albums: s.albums.map { Dated(value: Album($0.album), at: date($0.at)) },
            artists: s.artists.map { Dated(value: Artist($0.artist), at: date($0.at)) },
            history: s.history.map { Dated(value: Track($0.track), at: date($0.at)) },
            searches: s.searches, recents: s.recents.map(ItemRef.init), saved: s.saved.map(ItemRef.init),
            quality: StreamQuality(s.quality), autoplay: s.autoplay
        )
    }
}

extension PlaylistsContent {
    init(_ s: PlaylistsState) {
        self.init(playlists: s.playlists.map(UserPlaylist.init), folders: s.folders.map(UserFolder.init), pinned: s.pinned)
    }
}

extension Shelf {
    init(items: [T], loading: Bool, failed: Bool, millis: Int64) {
        self.init(items: items, loading: loading, failed: failed, at: millis > 0 ? date(millis) : .distantPast)
    }
}

extension HomeContent {
    init(_ s: HomeState) {
        self.init(
            songs: Shelf(items: s.songs.items.map(Track.init), loading: s.songs.loading, failed: s.songs.failed, millis: s.songs.at),
            albums: Shelf(items: s.albums.items.map(Album.init), loading: s.albums.loading, failed: s.albums.failed, millis: s.albums.at),
            artists: Shelf(items: s.artists.items.map(Artist.init), loading: s.artists.loading, failed: s.artists.failed, millis: s.artists.at),
            genres: s.genres.map { Genre(id: String($0.id), name: $0.name) },
            explore: Dictionary(uniqueKeysWithValues: s.explore.map { key, f in
                (key == 0 ? "" : String(key), ExploreShelves(
                    newAlbums: Shelf(items: f.newAlbums.items.map(Album.init), loading: f.newAlbums.loading, failed: f.newAlbums.failed, millis: f.newAlbums.at),
                    tracks: Shelf(items: f.tracks.items.map(Track.init), loading: f.tracks.loading, failed: f.tracks.failed, millis: f.tracks.at),
                    albums: Shelf(items: f.albums.items.map(Album.init), loading: f.albums.loading, failed: f.albums.failed, millis: f.albums.at)
                ))
            }),
            revision: s.revision
        )
    }
}

extension AccountContent {
    init(_ s: AccountState) {
        self.init(
            user: s.signedIn ? s.user.map { AccountUser(id: $0.id, email: $0.email ?? "", name: $0.name, image: $0.image) } : nil,
            profile: s.profile.map(Profile.init)
        )
    }
}

extension Profile {
    init(_ p: MonochromeCore.Profile) {
        self.init(
            username: p.username, displayName: p.displayName, avatarUrl: p.avatarUrl, about: p.about, website: p.website,
            banner: p.banner, status: p.status, lastfmUsername: p.lastfmUsername, favoriteAlbums: p.favoriteAlbums.map(FavoriteAlbum.init),
            publicPlaylists: p.publicPlaylists, publicLastfm: p.publicLastfm
        )
    }
}

extension SyncStatus {
    init(_ s: MonochromeCore.SyncStatus) {
        self.init(syncing: s.syncing, lastSynced: s.lastSynced > 0 ? date(s.lastSynced) : nil, error: s.error)
    }
}

extension ChallengeStatus {
    init(_ s: ChallengeState) {
        switch s {
        case .idle: self = .none
        case .running: self = .running
        case .interactive: self = .interactive
        case .failed: self = .failed
        }
    }
}

extension SourceChoice {
    init(_ c: MonochromeCore.SourceChoice) {
        self = switch c {
        case .automatic: .automatic
        case .source1: .source1
        case .source2: .source2
        case .source3: .source3
        }
    }
}

extension MonochromeCore.SourceChoice {
    init(_ c: SourceChoice) {
        self = switch c {
        case .automatic: .automatic
        case .source1: .source1
        case .source2: .source2
        case .source3: .source3
        }
    }
}

extension StreamInfo {
    init?(_ s: MonochromeCore.StreamInfo) {
        guard let url = URL(string: s.url) else { return nil }
        let q = qualityFromParam(param: s.quality).map(StreamQuality.init) ?? .lossless
        self.init(
            url: url, format: s.format, source: s.source, lossless: s.lossless, bitrate: s.bitrate.map(Int.init),
            quality: q, excluded: Int(s.excluded), choice: s.choice.map(SourceChoice.init), resolvedAt: s.resolvedAt
        )
    }
}

extension MonochromeCore.StreamInfo {
    init(_ s: StreamInfo) {
        self.init(
            url: s.url.absoluteString, format: s.format, source: s.source, lossless: s.lossless, bitrate: s.bitrate.map(Int32.init),
            quality: qualityInfo(quality: .init(s.quality)).param, excluded: Int32(s.excluded), resolvedAt: s.resolvedAt, choice: s.choice.map(MonochromeCore.SourceChoice.init)
        )
    }
}

extension AudioProbe {
    init(_ p: StreamProbe) {
        self.init(
            codec: p.codec, lossless: p.lossless, sampleRate: p.sampleRateHz.map(Int.init), bitDepth: p.bitDepth.map(Int.init),
            channels: p.channels.map(Int.init), bitrate: p.bitrateKbps.map(Int.init)
        )
    }
}
