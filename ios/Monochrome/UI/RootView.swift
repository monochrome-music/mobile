import SwiftUI

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(Router.self) private var router
    @Environment(PlayerEngine.self) private var player
    @Environment(DeviceConnect.self) private var devices
    private var shown: Bool { player.active || devices.remote != nil }

    var body: some View {
        @Bindable var router = router
        Group {
            if #available(iOS 26.1, *), ThemeLook.glass {
                GlassRoot()
            } else {
                legacy
            }
        }
        .environment(\.accent, model.accent)
        .sheet(item: $router.trackMenu) { track in
            TrackMenuSheet(track: track)
        }
        .sheet(item: Binding(get: { router.addToPlaylist.map(TrackBatch.init) }, set: { router.addToPlaylist = $0?.tracks })) { batch in
            AddToPlaylistSheet(tracks: batch.tracks)
        }
        .sheet(item: $router.invite) { JoinSheet(code: $0.id) }
        .exportHost()
        .onChange(of: shown) { _, active in if !active { router.playerExpanded = false } }
        .task(id: (devices.remoteTrack ?? player.currentTrack)?.cover) { await model.updateAccent(for: (devices.remoteTrack ?? player.currentTrack)?.cover) }

    }

    private var legacy: some View {
        ZStack(alignment: .bottom) {
                ZStack {
                    ForEach(Tab.allCases, id: \.self) { tab in
                        TabStack(tab: tab)
                            .opacity(router.tab == tab ? 1 : 0)
                            .allowsHitTesting(router.tab == tab)
                            .accessibilityHidden(router.tab != tab)
                    }
                }

                VStack(spacing: 0) {
                    UpdateBanner()
                    OfflineBanner()
                        .padding(.bottom, 10)
                        .animation(.spring(ratio: 0.9, stiffness: 300), value: model.downloads.offline)
                    SelectionBar()
                    if let toast = router.toast {
                        Toast(text: toast)
                            .padding(.bottom, 12)
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                    VStack(spacing: 0) {
                        if shown {
                            MiniPlayer()
                                .padding(.top, 8)
                                .transition(.move(edge: .bottom).combined(with: .opacity))
                        } else {
                            Color.clear.frame(height: 24)
                        }
                        TabBar()
                    }
                    .background(
                        LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: Mono.black.opacity(0.85), location: 0.28), .init(color: Mono.black, location: 0.6)], startPoint: .top, endPoint: .bottom)
                            .ignoresSafeArea(edges: .bottom)
                            .allowsHitTesting(false)
                    )
                }
                .frame(maxHeight: .infinity, alignment: .bottom)
                .ignoresSafeArea(.keyboard)

                if router.playerExpanded, shown {
                    FullPlayer()
                        .transition(.asymmetric(
                            insertion: .move(edge: .bottom).combined(with: .opacity).animation(.spring(ratio: 0.9, stiffness: 300)),
                            removal: .move(edge: .bottom).animation(.easeIn(duration: 0.28))
                        ))
                        .zIndex(2)
                }

                if shown { PlayerToast().zIndex(3) }

                ChallengeHost()
                    .padding(.bottom, router.playerExpanded && shown ? 140 : 64 + (shown ? 76 : 24) + 8)
                    .zIndex(3)
            }
            .background(Mono.black)
            .animation(.spring(ratio: 0.86, stiffness: 340), value: shown)
    }
}

@available(iOS 26.1, *)
private struct GlassRoot: View {
    @Environment(Router.self) private var router
    @Environment(PlayerEngine.self) private var player
    @Environment(DeviceConnect.self) private var devices
    private var shown: Bool { player.active || devices.remote != nil }

    var body: some View {
        ZStack(alignment: .bottom) {
            TabView(selection: Binding(get: { router.tab }, set: { router.select($0) })) {
                ForEach(Tab.allCases, id: \.self) { tab in
                    SwiftUI.Tab(tab.title, systemImage: tab.selectedIcon, value: tab, role: tab == .search ? .search : nil) {
                        TabStack(tab: tab)
                    }
                }
            }
            .tabBarMinimizeBehavior(.onScrollDown)
            .tabViewBottomAccessory(isEnabled: shown) { AccessoryPlayer() }
            .environment(\.glassChrome, true)

            if router.playerExpanded, shown {
                FullPlayer()
                    .transition(.asymmetric(
                        insertion: .move(edge: .bottom).combined(with: .opacity).animation(.spring(ratio: 0.9, stiffness: 300)),
                        removal: .move(edge: .bottom).animation(.easeIn(duration: 0.28))
                    ))
                    .zIndex(2)
            }

            if shown { PlayerToast().zIndex(3) }

            ChallengeHost()
                .padding(.bottom, router.playerExpanded && shown ? 140 : (shown ? 120 : 64))
                .zIndex(3)
        }
        .background(Mono.black)
        .animation(.spring(ratio: 0.86, stiffness: 340), value: shown)
    }
}

private struct PlayerToast: View {
    @Environment(Router.self) private var router

    var body: some View {
        ZStack {
            if router.playerExpanded, let toast = router.toast {
                Toast(text: toast)
                    .padding(.horizontal, 24)
                    .padding(.top, 60)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .frame(maxHeight: .infinity, alignment: .top)
        .allowsHitTesting(false)
        .animation(.spring(ratio: 0.86, stiffness: 340), value: router.toast)
    }
}

private struct BottomOverlays: View {
    @Environment(AppModel.self) private var model
    @Environment(Router.self) private var router

    var body: some View {
        VStack(spacing: 0) {
            UpdateBanner()
            OfflineBanner()
                .padding(.bottom, 10)
                .animation(.spring(ratio: 0.9, stiffness: 300), value: model.downloads.offline)
            SelectionBar()
            if let toast = router.toast {
                Toast(text: toast)
                    .padding(.bottom, 12)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.spring(ratio: 0.86, stiffness: 340), value: router.toast)
    }
}
struct TrackBatch: Identifiable {
    let tracks: [Track]
    var id: String { tracks.map(\.id).joined(separator: ",") }
}

struct TabStack: View {
    let tab: Tab
    @Environment(Router.self) private var router
    @Environment(\.glassChrome) private var glass

    var body: some View {
        NavigationStack(path: router.path(tab)) {
            root
                .bottomBarInset()
                .navigationDestination(for: Route.self) { route in
                    destination(route).bottomBarInset()
                }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if glass { BottomOverlays() }
        }
    }

    @ViewBuilder private var root: some View {
        switch tab {
        case .home: HomeScreen()
        case .search: SearchScreen()
        case .library: LibraryScreen()
        }
    }

    @ViewBuilder private func destination(_ route: Route) -> some View {
        switch route {
        case .album(let id): AlbumScreen(id: id)
        case .track(let id): TrackScreen(id: id)
        case .artist(let id): ArtistScreen(id: id)
        case .collection(.albums): SavedAlbumsScreen()
        case .collection(let kind): CollectionScreen(kind: kind)
        case .playlist(let id): PlaylistScreen(id: id)
        case .folder(let id): FolderScreen(id: id)
        case .genre(let id, let name): GenreScreen(id: id, name: name)
        case .settings: SettingsScreen()
        case .homeSettings: HomePageSettings()
        case .data: DataSettingsScreen()
        case .login: LoginScreen()
        case .account: AccountScreen()
        case .blocked: BlockedContentScreen()
        case .mix(let id): MixScreen(id: id)
        case .profile(let username): ProfileScreen(username: username)
        case .appearance: AppearanceScreen()
        case .podcasts: PodcastsScreen()
        case .podcast(let id): PodcastShowScreen(id: id)
        case .unreleased: UnreleasedScreen()
        case .unreleasedArtist(let id): UnreleasedArtistScreen(sheetId: id)
        case .unreleasedProject(let id, let era): UnreleasedProjectScreen(sheetId: id, era: era)
        }
    }
}

struct TabBar: View {
    @Environment(Router.self) private var router

    var body: some View {
        HStack(spacing: 0) {
            ForEach(Tab.allCases, id: \.self) { tab in
                let selected = router.tab == tab
                Button { router.select(tab) } label: {
                    VStack(spacing: 3) {
                        Image(systemName: selected ? tab.selectedIcon : tab.icon)
                            .font(.system(size: 22, weight: selected ? .semibold : .regular))
                            .frame(height: 26)
                        Text(tab.title).mono(.labelMedium)
                    }
                    .foregroundStyle(selected ? Mono.text : Mono.muted)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressStyle(scale: 0.92))
            }
        }
        .frame(height: 64)
    }
}

extension UINavigationController: @retroactive UIGestureRecognizerDelegate {
    override open func viewDidLoad() {
        super.viewDidLoad()
        interactivePopGestureRecognizer?.delegate = self
    }

    public func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        viewControllers.count > 1
    }
}

private struct BottomBarInset: ViewModifier {
    @Environment(PlayerEngine.self) private var player
    @Environment(DeviceConnect.self) private var devices
    private var shown: Bool { player.active || devices.remote != nil }
    @Environment(\.glassChrome) private var glass

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: .bottom, spacing: 0) {
            Color.clear.frame(height: glass ? 16 : 64 + (shown ? 76 : 24))
        }
    }
}

extension View {
    func bottomBarInset() -> some View { modifier(BottomBarInset()) }
}
