import Observation
import SwiftUI

enum Tab: Hashable, CaseIterable {
    case home, search, library

    var title: String {
        switch self {
        case .home: String(localized: "Home")
        case .search: String(localized: "Search")
        case .library: String(localized: "Library")
        }
    }

    var icon: String {
        switch self {
        case .home: "house"
        case .search: "magnifyingglass"
        case .library: "music.note.list"
        }
    }

    var selectedIcon: String {
        switch self {
        case .home: "house.fill"
        case .search: "magnifyingglass"
        case .library: "music.note.list"
        }
    }
}

enum CollectionKind: String, Hashable {
    case liked, history, albums
}

enum Route: Hashable {
    case album(String)
    case track(String)
    case artist(String)
    case collection(CollectionKind)
    case playlist(String)
    case folder(String)
    case genre(String, String)
    case settings
    case homeSettings
    case data
    case login
    case account
    case blocked
    case mix(String)
    case profile(String)
    case appearance
    case podcasts
    case podcast(String)
    case unreleased
    case unreleasedArtist(String)
    case unreleasedProject(String, String)
}

enum PlayerPanel: Hashable { case art, lyrics, queue }

@MainActor
@Observable
final class Router {
    var tab: Tab = .home
    var paths: [Tab: [Route]] = [.home: [], .search: [], .library: []]
    var playerExpanded = false
    var panel: PlayerPanel = .art
    var toast: String?
    var trackMenu: Track?
    var addToPlaylist: [Track]?
    var export: ExportRequest?
    var invite: Invite?
    @ObservationIgnored var waitingInvite: String?
    var searchFocusToken = 0
    @ObservationIgnored private var toastTask: Task<Void, Never>?

    func path(_ tab: Tab) -> Binding<[Route]> {
        Binding(get: { self.paths[tab] ?? [] }, set: { self.paths[tab] = $0 })
    }

    func open(_ route: Route) {
        playerExpanded = false
        if case .album(let id) = route, isPodcastShowId(id) {
            paths[tab, default: []].append(.podcast(id))
            return
        }
        if case .album(let id) = route, let r = unreleasedAlbum(id) {
            paths[tab, default: []].append(.unreleasedProject(r.sheetId, r.era))
            return
        }
        paths[tab, default: []].append(route)
    }

    func back() {
        _ = paths[tab]?.popLast()
    }

    func select(_ t: Tab) {
        if t == tab {
            paths[t] = []
            if t == .search { searchFocusToken += 1 }
        } else {
            tab = t
        }
    }

    func showToast(_ text: String) {
        toastTask?.cancel()
        withAnimation(.easeOut(duration: 0.2)) { toast = text }
        toastTask = Task {
            try? await Task.sleep(for: .milliseconds(max(1800, text.count * 60)))
            guard !Task.isCancelled else { return }
            withAnimation(.easeIn(duration: 0.2)) { toast = nil }
        }
    }

    func handle(_ url: URL) -> Bool {
        if url.host == "monochrome.st" || url.host == "www.monochrome.st" {
            let parts = url.pathComponents.filter { $0 != "/" }
            guard parts.count >= 2 else { return false }
            switch parts[0] {
            case "userplaylist": open(.playlist(parts[1]))
            case "album": open(.album(parts[1]))
            case "artist": open(.artist(parts[1]))
            default: return false
            }
            return true
        }
        return false
    }
}

@MainActor
@Observable
final class AppModel {
    let data: MonoData
    let library: LibraryStore
    let home: HomeFeedStore
    let session: SessionStore
    let account: AccountStore
    let downloads: DownloadStore
    let player: PlayerEngine
    let router = Router()
    let devices: DeviceConnect
    var accent: Color = Mono.defaultAccent

    init(data: MonoData) {
        self.data = data
        library = LibraryStore(data: data)
        home = HomeFeedStore(data: data)
        session = SessionStore(data: data)
        account = AccountStore(data: data)
        downloads = DownloadStore(data: data)
        player = PlayerEngine(data: data, library: library, downloads: downloads)
        devices = DeviceConnect(data: data, library: library, player: player, router: router)
        MenuStore.shared.attach(data)
        CoverStore.shared.attach(data)
        data.connect { [weak self] in self?.handle($0) }
        library.load()
        home.load()
        session.load()
        account.load()
        downloads.load()
    }

    private func handle(_ event: CoreEvent) {
        switch event {
        case .library(let c, let r): library.apply(c, revision: r)
        case .playlists(let c, let r): library.apply(c, revision: r)
        case .account(let c): account.apply(c)
        case .accountMessage(let m): router.showToast(coreText(m))
        case .sync(let s): account.apply(s)
        case .apiRoot(let root): library.applyAPIRoot(root)
        case .home(let c): home.apply(c)
        case .challenge(let c): session.apply(c)
        case .downloads(let c): downloads.apply(c)
        case .downloadProgress(let p): downloads.apply(p)
        case .customCovers(let m):
            CoverStore.shared.apply(m)
            player.updateNowPlaying()
        case .sourceUnavailable(let title, let source):
            router.showToast(String(localized: "\(source.label) isn't available for “\(title)”. Using Automatic.", comment: "Toast when the source chosen for a song fails. First %@ is Source 1, 2 or 3; second %@ is the song title."))
        case .auth(let e, let c):
            account.apply(e, c)
            if case .signedIn = e, let code = router.waitingInvite {
                router.waitingInvite = nil
                Task {
                    try? await Task.sleep(for: .milliseconds(700))
                    router.invite = Invite(id: code)
                }
            }
            switch e {
            case .signedIn(restored: false): router.showToast((c.profile?.displayName ?? c.user?.name).map { String(localized: "Signed in as \($0)") } ?? String(localized: "Signed in"))
            case .signedOut(expired: false): router.showToast(String(localized: "Signed out"))
            case .signedIn, .signedOut, .profileUpdated: break
            }
        }
    }

    func start() async {
        Audio.configure()
        if ProcessInfo.processInfo.arguments.contains("-MonoDemoChallenge") { session.showDemoFailure() }
        await account.restore()
    }

    func updateAccent(for artwork: String?) async {
        let c = await AccentExtractor.accent(for: artwork)
        withAnimation(.easeInOut(duration: 0.6)) { accent = c }
    }
}

extension EnvironmentValues {
    @Entry var accent: Color = Mono.defaultAccent
}
