package st.monochrome.app.ui

import st.monochrome.app.ui.components.rememberGlassSource
import st.monochrome.app.ui.components.LocalGlassStage
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.ui.semantics.Role
import st.monochrome.app.ui.components.LocalGlassSource
import st.monochrome.app.ui.components.glass
import st.monochrome.app.ui.components.glassSource
import st.monochrome.app.ui.components.GlassTabs
import st.monochrome.app.ui.components.glassTouch
import st.monochrome.app.ui.components.rememberGlassTouch
import st.monochrome.app.ui.components.swell
import st.monochrome.app.ui.theme.MonoStyle
import st.monochrome.app.ui.theme.PlayerStyle
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.scaleIn
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import st.monochrome.app.AppContainer
import st.monochrome.app.R
import st.monochrome.app.data.Track
import st.monochrome.app.data.cover
import st.monochrome.app.data.isPodcastShowId
import st.monochrome.app.data.unreleasedAlbum
import st.monochrome.app.ui.unreleased.UnreleasedArtistScreen
import st.monochrome.app.ui.unreleased.UnreleasedProjectScreen
import st.monochrome.app.ui.unreleased.UnreleasedScreen
import st.monochrome.app.playback.PlayerConnection
import st.monochrome.app.ui.account.AccountScreen
import st.monochrome.app.ui.account.ProfileScreen
import st.monochrome.app.ui.account.LoginScreen
import st.monochrome.app.ui.album.AlbumScreen
import st.monochrome.app.ui.artist.ArtistScreen
import st.monochrome.app.ui.components.SelectionBar
import st.monochrome.app.ui.components.TrackMenuSheet
import st.monochrome.app.ui.components.TrackSelectable
import st.monochrome.app.ui.home.GenreScreen
import st.monochrome.app.ui.home.HomeScreen
import st.monochrome.app.ui.library.CollectionScreen
import st.monochrome.app.ui.library.LibraryScreen
import st.monochrome.app.ui.mix.MixScreen
import st.monochrome.app.ui.player.FullPlayer
import st.monochrome.app.ui.player.MiniPlayer
import st.monochrome.app.ui.playlist.AddToPlaylistSheet
import st.monochrome.app.ui.playlist.JoinSheet
import st.monochrome.app.ui.playlist.PlaylistScreen
import st.monochrome.app.ui.podcast.PodcastShowScreen
import st.monochrome.app.ui.podcast.PodcastsScreen
import st.monochrome.app.ui.search.SearchScreen
import st.monochrome.app.ui.settings.PlaybackSettingsScreen
import st.monochrome.app.ui.settings.BlockedContentScreen
import st.monochrome.app.ui.settings.HomePageSettingsScreen
import st.monochrome.app.ui.settings.AppearanceScreen
import st.monochrome.app.ui.settings.DataSettingsScreen
import st.monochrome.app.ui.settings.SettingsScreen
import st.monochrome.app.ui.theme.Appearance
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.rememberAccent
import st.monochrome.app.ui.track.TrackScreen
import st.monochrome.core.AuthEvent
import st.monochrome.core.LinkTarget

private enum class Tab(@StringRes val label: Int, val icon: ImageVector, val selectedIcon: ImageVector) {
    Home(R.string.tab_home, Icons.Outlined.Home, Icons.Rounded.Home),
    Search(R.string.tab_search, Icons.Rounded.Search, Icons.Rounded.Search),
    Library(R.string.tab_library, Icons.AutoMirrored.Rounded.QueueMusic, Icons.AutoMirrored.Rounded.QueueMusic),
}

@Composable
fun MonoRoot(container: AppContainer, player: PlayerConnection, openPlayer: MutableStateFlow<Boolean>) {
    val nav = rememberNavController()
    val playerState by player.state.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    var menuTrack by remember { mutableStateOf<Track?>(null) }
    var addTracks by remember { mutableStateOf<List<Track>?>(null) }
    var toast by remember { mutableStateOf<Pair<String, Long>?>(null) }
    val accent by rememberAccent(playerState.current?.cover)
    val requestedOpen by openPlayer.collectAsStateWithLifecycle()

    LaunchedEffect(requestedOpen) {
        if (requestedOpen) {
            if (playerState.active) expanded = true
            openPlayer.value = false
        }
    }
    LaunchedEffect(playerState.active) { if (!playerState.active) expanded = false }
    val view = LocalView.current
    val lightBars = Appearance.colors.light && !(expanded && playerState.active)
    LaunchedEffect(lightBars) {
        (view.context as? Activity)?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).run {
                isAppearanceLightStatusBars = lightBars
                isAppearanceLightNavigationBars = lightBars
            }
        }
    }
    LaunchedEffect(toast) {
        if (toast != null) {
            delay(1800)
            toast = null
        }
    }

    fun selectTab(t: Tab) {
        if (t == tab) {
            nav.popBackStack(nav.graph.findStartDestination().id, inclusive = false)
            if (t != Tab.Home) nav.navigate(if (t == Tab.Search) SearchRoute() else LibraryRoute) { launchSingleTop = true }
            return
        }
        tab = t
        val route: Any = when (t) {
            Tab.Home -> HomeRoute
            Tab.Search -> SearchRoute()
            Tab.Library -> LibraryRoute
        }
        nav.navigate(route) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val context = LocalContext.current
    var askedNotify by rememberSaveable { mutableStateOf(false) }
    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    val resources = LocalResources.current
    val actions = remember(container, player, nav, resources) {
        MonoActions(
            resources = resources,
            container = container,
            player = player,
            openAlbum = { expanded = false; nav.navigate(if (isPodcastShowId(it)) PodcastShowRoute(it) else unreleasedAlbum(it)?.let { r -> UnreleasedProjectRoute(r.sheetId, r.era) } ?: AlbumRoute(it)) },
            openArtist = { expanded = false; nav.navigate(ArtistRoute(it)) },
            openCollection = { nav.navigate(CollectionRoute(it)) },
            openSearch = { q -> if (q == null) selectTab(Tab.Search) else nav.navigate(SearchRoute(q)) },
            openSettings = { nav.navigate(SettingsRoute) { launchSingleTop = true } },
            back = { nav.popBackStack() },
            showTrackMenu = { menuTrack = it },
            toast = { toast = it to System.nanoTime() },
            openPlaylist = { expanded = false; nav.navigate(PlaylistRoute(it)) },
            openMix = { expanded = false; nav.navigate(MixRoute(it)) },
            openLogin = { nav.navigate(LoginRoute) { launchSingleTop = true } },
            openAccount = { nav.navigate(AccountRoute) { launchSingleTop = true } },
            openProfile = { expanded = false; nav.navigate(ProfileRoute(it)) },
            openAppearance = { nav.navigate(AppearanceRoute) { launchSingleTop = true } },
            addToPlaylist = { addTracks = it },
            openTrack = { expanded = false; nav.navigate(TrackRoute(it)) },
            openBlocked = { nav.navigate(BlockedRoute) { launchSingleTop = true } },
            download = { tracks ->
                if (Build.VERSION.SDK_INT >= 33 && !askedNotify &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    askedNotify = true
                    notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                container.downloads.download(tracks)
                toast = (if (tracks.size == 1) resources.getString(R.string.root_downloading_one) else resources.getQuantityString(R.plurals.root_downloading_count, tracks.size, tracks.size)) to System.nanoTime()
            },
            openPlaybackSettings = { nav.navigate(PlaybackSettingsRoute) { launchSingleTop = true } },
            navigate = { nav.navigate(it) },
            openData = { nav.navigate(DataRoute) { launchSingleTop = true } },
        )
    }

    val linkedPlaylist by container.openPlaylist.collectAsStateWithLifecycle()
    LaunchedEffect(linkedPlaylist) {
        linkedPlaylist?.let {
            actions.openPlaylist(it)
            container.openPlaylist.value = null
        }
    }
    var invite by rememberSaveable { mutableStateOf<String?>(null) }
    var inviteWaiting by rememberSaveable { mutableStateOf(false) }
    val link by container.menu.links.collectAsStateWithLifecycle()
    LaunchedEffect(link) {
        when (val l = link) {
            null -> return@LaunchedEffect
            is LinkTarget.Album -> actions.openAlbum(l.id)
            is LinkTarget.Artist -> actions.openArtist(l.id)
            is LinkTarget.Track -> actions.openTrack(l.id)
            is LinkTarget.Playlist -> actions.openPlaylist(l.id)
            is LinkTarget.UserPlaylist -> actions.openPlaylist(l.id)
            is LinkTarget.Mix -> actions.openMix(l.id)
            is LinkTarget.User -> actions.openProfile(l.name)
            is LinkTarget.Join -> {
                invite = l.code
                inviteWaiting = false
            }
        }
        container.menu.links.value = null
    }
    LaunchedEffect(container.account) {
        container.account.messages.collect { actions.toast(actions.core(it)) }
    }
    LaunchedEffect(container.resolver) {
        container.resolver.messages.collect { actions.toast(actions.text(it)) }
    }
    LaunchedEffect(container.connect) {
        container.connect.messages.collect { actions.toast(actions.text(it)) }
    }
    LaunchedEffect(container.account) {
        container.account.events.collect { e ->
            val here = nav.currentDestination
            when (e) {
                is AuthEvent.SignedIn -> {
                    inviteWaiting = false
                    if (!e.restored && here?.hasRoute<LoginRoute>() == true) {
                        actions.toast(actions.str(R.string.root_signed_in))
                        nav.popBackStack()
                    }
                }
                is AuthEvent.SignedOut -> {
                    if (e.expired) actions.toast(actions.str(R.string.root_session_expired))
                    if (here?.hasRoute<AccountRoute>() == true) nav.popBackStack()
                }
                is AuthEvent.ProfileUpdated -> {}
            }
        }
    }

    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val floating = MonoStyle.player == PlayerStyle.Floating
    val bottomPad = navInset + when {
        floating -> 8.dp + 62.dp + (if (playerState.active) 58.dp else 0.dp) + 16.dp
        playerState.active -> 140.dp
        else -> 88.dp
    }
    val backdrop = rememberGlassSource()
    val playing = rememberGlassSource(idle = true)
    val playerOpen = expanded && playerState.active
    val contentPadding = PaddingValues(bottom = bottomPad)

    val side = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    CompositionLocalProvider(LocalMono provides actions, LocalAccent provides accent, LocalGlassSource provides backdrop, LocalGlassStage provides if (playerOpen) playing else backdrop) {
        Box(Modifier.fillMaxSize().background(Mono.Black)) {
            NavHost(
                nav,
                startDestination = HomeRoute,
                modifier = Modifier.fillMaxSize().glassSource(backdrop),
                enterTransition = { if (betweenTabs()) fadeIn(tween(200, 60)) + scaleIn(tween(260, 60), 0.985f) else slideInHorizontally(slide) { it * side } },
                exitTransition = { if (betweenTabs()) fadeOut(tween(110)) else slideOutHorizontally(slide) { -it * side * 3 / 10 } + fadeOut(tween(320), 0.45f) },
                popEnterTransition = { if (betweenTabs()) fadeIn(tween(200, 60)) + scaleIn(tween(260, 60), 0.985f) else slideInHorizontally(slide) { -it * side * 3 / 10 } + fadeIn(tween(320), 0.45f) },
                popExitTransition = { if (betweenTabs()) fadeOut(tween(110)) else slideOutHorizontally(slide) { it * side } },
                predictivePopEnterTransition = { if (betweenTabs()) fadeIn() else slideInHorizontally { -it * side * 3 / 10 } + fadeIn(initialAlpha = 0.45f) },
                predictivePopExitTransition = { if (betweenTabs()) fadeOut() else slideOutHorizontally { it * side } },
            ) {
                page<HomeRoute> { HomeScreen(contentPadding) }
                page<SearchRoute> { TrackSelectable("search") { SearchScreen(it.toRoute<SearchRoute>().query, contentPadding) } }
                page<LibraryRoute> { TrackSelectable("library") { LibraryScreen(contentPadding) } }
                page<AlbumRoute> { TrackSelectable("album:${it.id}") { AlbumScreen(it.toRoute<AlbumRoute>().id, contentPadding) } }
                page<ArtistRoute> { ArtistScreen(it.toRoute<ArtistRoute>().id, contentPadding) }
                page<CollectionRoute> { TrackSelectable("collection:${it.id}") { CollectionScreen(it.toRoute<CollectionRoute>().kind, contentPadding) } }
                page<SettingsRoute> { SettingsScreen(contentPadding) }
                page<DataRoute> { DataSettingsScreen(contentPadding) }
                page<LoginRoute> { LoginScreen(contentPadding) }
                page<AccountRoute> { AccountScreen(contentPadding) }
                page<PlaybackSettingsRoute> { PlaybackSettingsScreen(contentPadding) }
                page<PlaylistRoute> { TrackSelectable("playlist:${it.id}") { PlaylistScreen(it.toRoute<PlaylistRoute>().id, contentPadding) } }
                page<TrackRoute> { TrackScreen(it.toRoute<TrackRoute>().id, contentPadding) }
                page<BlockedRoute> { BlockedContentScreen(contentPadding) }
                page<MixRoute> { MixScreen(it.toRoute<MixRoute>().id, contentPadding) }
                page<GenreRoute> { it.toRoute<GenreRoute>().let { r -> GenreScreen(r.id, r.name, contentPadding) } }
                page<HomeSettingsRoute> { HomePageSettingsScreen(contentPadding) }
                page<ProfileRoute> { ProfileScreen(it.toRoute<ProfileRoute>().username, contentPadding) }
                page<AppearanceRoute> { AppearanceScreen(contentPadding) }
                page<PodcastsRoute> { PodcastsScreen(contentPadding) }
                page<PodcastShowRoute> { PodcastShowScreen(it.toRoute<PodcastShowRoute>().id, contentPadding) }
                page<UnreleasedRoute> { UnreleasedScreen(contentPadding) }
                page<UnreleasedArtistRoute> { it.toRoute<UnreleasedArtistRoute>().let { r -> TrackSelectable("unreleased:${r.sheetId}") { UnreleasedArtistScreen(r.sheetId, contentPadding) } } }
                page<UnreleasedProjectRoute> { it.toRoute<UnreleasedProjectRoute>().let { r -> TrackSelectable("unreleased:${r.sheetId}/${r.era}") { UnreleasedProjectScreen(r.sheetId, r.era, contentPadding) } } }
            }

            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                SelectionBar()
                CoverHost()
                UpdateHost(Modifier.padding(bottom = 10.dp))
                ExportHost(Modifier.align(Alignment.CenterHorizontally).padding(bottom = 10.dp))
                OfflineBanner(Modifier.align(Alignment.CenterHorizontally).padding(bottom = 10.dp))
                toast?.let { (msg, _) ->
                    Text(
                        msg,
                        style = MaterialTheme.typography.labelLarge,
                        color = Mono.Black,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 10.dp)
                            .clip(RoundedCornerShape(10.dp)).background(Mono.Text).padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
                if (floating) Column(
                    Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Mono.Black.copy(alpha = 0.7f))))
                        .navigationBarsPadding().padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (playerState.active) MiniPlayer(onExpand = { expanded = true })
                    FloatingBar(tab, ::selectTab)
                } else Column(Modifier.fillMaxWidth()) {
                    Box(
                        Modifier.fillMaxWidth().background(
                            Brush.verticalGradient(listOf(Color.Transparent, Mono.Black.copy(alpha = 0.85f))),
                        ),
                    ) {
                        if (playerState.active) CompositionLocalProvider(LocalContentColor provides Color.White) { MiniPlayer(onExpand = { expanded = true }, modifier = Modifier.padding(top = 8.dp)) }
                        else Spacer(Modifier.fillMaxWidth().height(24.dp))
                    }
                    Box(Modifier.fillMaxWidth().background(Mono.Black).navigationBarsPadding()) {
                        BottomBar(tab, ::selectTab)
                    }
                }
            }

            AnimatedVisibility(
                visible = expanded && playerState.active,
                enter = slideInVertically(tween(320)) { it } + fadeIn(tween(200)),
                exit = slideOutVertically(tween(280)) { it } + fadeOut(tween(280)),
            ) {
                CompositionLocalProvider(LocalContentColor provides Color.White, LocalGlassStage provides playing) { Box(Modifier.fillMaxSize().glassSource(playing)) { FullPlayer(onCollapse = { expanded = false }) } }
            }

            ChallengeHost(
                container.session,
                onRetried = { player.toggle() },
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(bottom = if (expanded) navInset + 140.dp else bottomPad + 8.dp),
            )

            menuTrack?.let { TrackMenuSheet(it) { menuTrack = null } }
            addTracks?.let { AddToPlaylistSheet(it) { addTracks = null } }
            invite?.takeIf { !inviteWaiting }?.let {
                JoinSheet(it, onSignIn = { inviteWaiting = true; actions.openLogin() }, onDismiss = { invite = null })
            }
        }
    }
}

private val slide = spring(1f, 340f, IntOffset.VisibilityThreshold)

private fun AnimatedContentTransitionScope<NavBackStackEntry>.betweenTabs() = listOf(initialState, targetState).all { e ->
    e.destination.run { hasRoute<HomeRoute>() || hasRoute<LibraryRoute>() || hasRoute<SearchRoute>() }
}

@Composable
private fun FloatingBar(current: Tab, onSelect: (Tab) -> Unit) {
    val lit = Mono.Text.copy(alpha = 0.14f)
    Row(Modifier.fillMaxWidth().height(62.dp).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val tabs = listOf(Tab.Home, Tab.Library)
        GlassTabs(tabs.size, tabs.indexOf(current), { onSelect(tabs[it]) }, Modifier.weight(1f).fillMaxHeight()) { i ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(tabs[i].selectedIcon, null, tint = Mono.Text, modifier = Modifier.size(26.dp))
                Text(stringResource(tabs[i].label), style = MaterialTheme.typography.labelSmall, color = Mono.Text, maxLines = 1)
            }
        }
        val touch = rememberGlassTouch()
        val on by animateColorAsState(if (current == Tab.Search) lit else lit.copy(alpha = 0f), tween(220), label = "search")
        Box(
            Modifier.size(62.dp).swell(touch).glassTouch(touch).glass(CircleShape, touch).padding(4.dp).clip(CircleShape).background(on)
                .selectable(current == Tab.Search, remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(Tab.Search) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Tab.Search.selectedIcon, stringResource(Tab.Search.label), tint = Mono.Text, modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
private fun BottomBar(current: Tab, onSelect: (Tab) -> Unit) {
    Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
        Tab.entries.forEach { t ->
            val selected = t == current
            Column(
                Modifier.weight(1f).fillMaxSize().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onSelect(t) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val label = stringResource(t.label)
                Icon(
                    if (selected) t.selectedIcon else t.icon,
                    label,
                    tint = if (selected) Mono.Text else Mono.Muted,
                    modifier = Modifier.size(26.dp),
                )
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) Mono.Text else Mono.Muted,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}

private inline fun <reified T : Any> NavGraphBuilder.page(
    noinline content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) {
    composable<T> { entry ->
        val scope = this
        Box(Modifier.fillMaxSize().background(Mono.Black)) { scope.content(entry) }
    }
}
