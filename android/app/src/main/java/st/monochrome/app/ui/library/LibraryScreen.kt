package st.monochrome.app.ui.library

import androidx.compose.material.icons.rounded.Group
import st.monochrome.app.ui.components.SelectableTracks
import st.monochrome.app.ui.components.TrackSelectable
import st.monochrome.app.ui.components.GlassShelf
import st.monochrome.app.ui.components.GlassActions
import st.monochrome.app.ui.components.GlassAction
import st.monochrome.app.ui.components.GlassTabs
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.rounded.AutoAwesome
import st.monochrome.app.ui.playlist.SmartPlaylistDialog
import st.monochrome.app.ui.theme.headingCase
import st.monochrome.app.ui.theme.MonoStyle
import st.monochrome.app.i18n.savedPlaylistSubtitle
import st.monochrome.app.i18n.savedMixTitle
import st.monochrome.app.i18n.savedMixSubtitle
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import st.monochrome.app.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import st.monochrome.app.data.ItemRef
import st.monochrome.app.data.albumFolders
import st.monochrome.app.data.byId
import st.monochrome.app.data.done
import st.monochrome.app.data.formatBytes
import st.monochrome.app.data.inFolders
import st.monochrome.app.data.playlistFolders
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.AlbumCard
import st.monochrome.app.ui.components.ArtistCard
import st.monochrome.app.ui.components.ConfirmDialog
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.PillButton
import st.monochrome.app.ui.components.PinnedRow
import st.monochrome.app.ui.components.TrackRow
import st.monochrome.app.ui.playlist.ImportPlaylistButton
import st.monochrome.app.ui.playlist.PlaylistEditorDialog
import st.monochrome.app.ui.search.ListRow
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono

private val Tabs = listOf(
    R.string.library_tab_liked,
    R.string.library_tab_albums,
    R.string.library_tab_artists,
    R.string.library_tab_playlists,
    R.string.library_tab_downloads,
)

@Composable
fun LibraryScreen(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    var folderId by rememberSaveable { mutableStateOf<String?>(null) }
    val pager = rememberPagerState { Tabs.size }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pager) {
        snapshotFlow { !pager.isScrollInProgress && pager.currentPageOffsetFraction != 0f }.collectLatest { stuck ->
            if (!stuck) return@collectLatest
            delay(120)
            scope.launch { pager.animateScrollToPage(pager.currentPage) }
        }
    }
    val accent = LocalAccent.current

    folderId?.let { id ->
        BackHandler { folderId = null }
        FolderView(id, contentPadding) { folderId = null }
        return
    }

    GlassShelf(
        reset = pager.currentPage,
        top = {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, bottom = 4.dp).height(56.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(headingCase(stringResource(R.string.library_title)), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f))
                GlassActions(
                    GlassAction(Icons.Rounded.Group, stringResource(R.string.party_nav), mono.openParty),
                    GlassAction(Icons.Rounded.History, stringResource(R.string.collection_history_title)) { mono.openCollection("history") },
                    GlassAction(Icons.Rounded.Settings, stringResource(R.string.library_settings), mono.openSettings),
                )
            }
            PinnedRow()
        },
        bar = {
            GlassTabs(
                Tabs.size,
                pager.targetPage,
                { scope.launch { pager.animateScrollToPage(it) } },
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().height(48.dp),
                scroll = rememberScrollState(),
            ) { i ->
                Text(
                    stringResource(Tabs[i]),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (pager.targetPage == i) Mono.Text else Mono.Muted,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        },
    ) { room ->
        val inner = PaddingValues(top = room.calculateTopPadding(), bottom = contentPadding.calculateBottomPadding())
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { it }) { page ->
            when (page) {
                0 -> TrackSelectable("library-liked") { LikedTracksPage(inner) }
                1 -> AlbumsPage(inner) { folderId = it }
                2 -> ArtistsPage(inner)
                3 -> PlaylistsPage(inner) { folderId = it }
                else -> TrackSelectable("downloads") { DownloadsPage(inner) }
            }
        }
    }
}

@Composable
private fun LikedTracksPage(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val lib by mono.library.state.collectAsStateWithLifecycle()
    LikedTracksList(lib.liked, contentPadding)
}

@Composable
private fun AlbumsPage(contentPadding: PaddingValues, openFolder: (String) -> Unit) {
    val mono = LocalMono.current
    val lib by mono.library.state.collectAsStateWithLifecycle()
    val state by mono.playlists.state.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    val folders = remember(state.folders) { state.albumFolders.sortedByDescending { it.createdAt } }
    val albums = remember(lib.albums, folders) {
        val hidden = folders.flatMapTo(HashSet()) { it.albums }
        lib.albums.filter { it.album.id !in hidden }
    }
    if (lib.albums.isEmpty() && folders.isEmpty()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
            item(key = "empty") { MessageState(stringResource(R.string.library_albums_empty_title), stringResource(R.string.library_albums_empty_body), icon = Icons.Rounded.Album) }
        }
        return
    }
    LazyVerticalGrid(
        GridCells.Adaptive(MonoStyle.card(150.dp)),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = contentPadding.calculateTopPadding() + 16.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "actions", span = { GridItemSpan(maxLineSpan) }) {
            Row { PillButton(stringResource(R.string.library_new_folder), icon = Icons.Rounded.CreateNewFolder) { creating = true } }
        }
        items(folders, key = { "f:" + it.id }) { f -> FolderCard(f, { openFolder(f.id) }, Modifier.fillMaxWidth()) }
        items(albums, key = { it.album.id }) { s ->
            AlbumCard(s.album, onClick = { mono.open(s.album) }, modifier = Modifier.fillMaxWidth())
        }
    }
    if (creating) FolderDialog(null, onDismiss = { creating = false }) { name, cover ->
        val f = mono.playlists.createAlbumFolder(name, cover)
        creating = false
        openFolder(f.id)
    }
}

@Composable
private fun ArtistsPage(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val lib by mono.library.state.collectAsStateWithLifecycle()
    if (lib.artists.isEmpty()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
            item(key = "empty") { MessageState(stringResource(R.string.library_artists_empty_title), stringResource(R.string.library_artists_empty_body), icon = Icons.Rounded.Person) }
        }
        return
    }
    LazyVerticalGrid(
        GridCells.Adaptive(MonoStyle.card(104.dp)),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = contentPadding.calculateTopPadding() + 16.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(lib.artists, key = { it.artist.id }) { s ->
            ArtistCard(s.artist, onClick = { mono.open(s.artist) }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun PlaylistsPage(contentPadding: PaddingValues, openFolder: (String) -> Unit) {
    val mono = LocalMono.current
    val state by mono.playlists.state.collectAsStateWithLifecycle()
    val lib by mono.library.state.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    var creatingSmart by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var creatingFolder by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<String?>(null) }
    val folders = remember(state.folders) { state.playlistFolders.sortedByDescending { it.createdAt } }
    val pinned = remember(state.pinned, state.playlists) { state.pinned.mapNotNull(state::byId) }
    val others = remember(state.playlists, state.pinned, state.folders) {
        val hidden = state.inFolders
        state.playlists.filter { it.id !in state.pinned && it.id !in hidden }.sortedByDescending { it.updatedAt }
    }
    val saved = lib.saved
    val empty = folders.isEmpty() && state.playlists.isEmpty() && saved.isEmpty()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
        item(key = "actions") {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PillButton(stringResource(R.string.library_new_playlist), icon = Icons.Rounded.Add) { creating = true }
                PillButton(stringResource(R.string.smart_new), icon = Icons.Rounded.AutoAwesome) { creatingSmart = true }
                PillButton(stringResource(R.string.library_new_folder), icon = Icons.Rounded.CreateNewFolder) { creatingFolder = true }
                ImportPlaylistButton()
            }
        }
        if (empty) item(key = "empty") {
            MessageState(stringResource(R.string.library_playlists_empty_title), stringResource(R.string.library_playlists_empty_body), icon = Icons.AutoMirrored.Rounded.QueueMusic)
        }
        items(folders, key = { "f:" + it.id }) { f -> FolderRow(f) { openFolder(f.id) } }
        items(pinned, key = { "p:" + it.id }) { p ->
            PlaylistMenuRow(p, pinned = true, onClick = { mono.openPlaylist(p.id) }, onMenu = { menu = p.id })
        }
        items(others, key = { "u:" + it.id }) { p ->
            PlaylistMenuRow(p, pinned = false, onClick = { mono.openPlaylist(p.id) }, onMenu = { menu = p.id })
        }
        if (saved.isNotEmpty()) {
            item(key = "savedHeader") {
                Text(
                    stringResource(R.string.library_saved_header),
                    style = MaterialTheme.typography.titleMedium,
                    color = Mono.Muted,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp),
                )
            }
            items(saved, key = { "s:" + it.kind + it.id }) { s -> SavedRow(s) }
        }
        item(key = "bottom") { Spacer(Modifier.padding(bottom = 8.dp)) }
    }

    menu?.let { id -> PlaylistMenuSheet(id) { menu = null } }
    if (creating) PlaylistEditorDialog(null, onDismiss = { creating = false }) { name, description, cover, isPublic ->
        val p = mono.playlists.create(name, emptyList(), description, cover, isPublic)
        creating = false
        mono.openPlaylist(p.id)
    }
    if (creatingSmart) SmartPlaylistDialog(null, onDismiss = { creatingSmart = false }) { name, rules ->
        creatingSmart = false
        scope.launch { mono.openPlaylist(mono.playlists.createSmart(name, rules).id) }
    }
    if (creatingFolder) FolderDialog(null, onDismiss = { creatingFolder = false }) { name, cover ->
        mono.playlists.createFolder(name, cover)
        creatingFolder = false
    }
}

@Composable
private fun SavedRow(item: ItemRef) {
    val mono = LocalMono.current
    val accent = LocalAccent.current
    val res = LocalResources.current
    ListRow(
        item.artwork,
        if (item.kind == "mix") res.savedMixTitle(item.id, item.title) else item.title,
        when (item.kind) {
            "playlist" -> res.savedPlaylistSubtitle(item)
            "mix" -> res.savedMixSubtitle(item.subtitle)
            else -> item.subtitle
        },
        trailing = {
            IconButton(onClick = {
                mono.library.toggleSaved(item)
                mono.toast(mono.str(R.string.toast_removed_from_library))
            }) { Icon(Icons.Rounded.Favorite, stringResource(R.string.action_remove_from_library), tint = accent) }
        },
    ) {
        if (item.kind == "playlist") mono.openPlaylist(item.id)
        else mono.openMix(item.id)
    }
}

@Composable
private fun DownloadsPage(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val from = stringResource(R.string.library_tab_downloads)
    val state by mono.downloads.state.collectAsStateWithLifecycle()
    val ready = remember(state.items) { state.items.filter { it.done }.map { it.track } }
    var confirm by remember { mutableStateOf(false) }
    SelectableTracks(remember(state.items) { state.items.map { it.track } })
    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
        item(key = "storage") { DownloadsStorage(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp)) }
        if (state.items.isEmpty()) {
            item(key = "empty") {
                MessageState(
                    stringResource(R.string.library_downloads_empty_title),
                    stringResource(R.string.library_downloads_empty_body),
                    icon = Icons.Rounded.DownloadForOffline,
                )
            }
            return@LazyColumn
        }
        item(key = "summary") {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.library_downloads_summary, pluralStringResource(R.plurals.common_song_count, state.completed, state.completed), formatBytes(state.totalBytes)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Mono.Muted,
                    )
                    if (state.pending > 0) Text(
                        pluralStringResource(R.plurals.library_downloads_pending, state.pending, state.pending),
                        style = MaterialTheme.typography.bodySmall,
                        color = Mono.Muted,
                    )
                }
                if (ready.isNotEmpty()) {
                    PillButton(stringResource(R.string.action_shuffle), icon = Icons.Rounded.Shuffle) { mono.player.play(ready, shuffle = true, from = from) }
                    PillButton(stringResource(R.string.action_play), filled = true, icon = Icons.Rounded.PlayArrow) { mono.player.play(ready, from = from) }
                }
            }
        }
        item(key = "manage") {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.failed > 0) PillButton(pluralStringResource(R.plurals.library_downloads_retry_failed, state.failed, state.failed), icon = Icons.Rounded.Refresh) { mono.downloads.retryFailed() }
                if (ready.isNotEmpty()) PillButton(stringResource(R.string.library_downloads_export), icon = Icons.Rounded.FileDownload) { mono.container.exporter.request(ready.map { it.id }, true) }
                PillButton(stringResource(R.string.library_downloads_remove_all), icon = Icons.Rounded.DeleteOutline) { confirm = true }
            }
        }
        items(state.items, key = { it.track.id }) { d ->
            TrackRow(d.track, onClick = {
                val i = ready.indexOfFirst { it.id == d.track.id }
                if (i >= 0) mono.player.play(ready, i, from = from)
                else mono.player.play(listOf(d.track), from = from)
            })
        }
    }
    if (confirm) ConfirmDialog(
        stringResource(R.string.library_downloads_remove_all_title),
        stringResource(R.string.library_downloads_remove_all_body, formatBytes(state.totalBytes)),
        stringResource(R.string.library_downloads_remove_all),
        onConfirm = {
            confirm = false
            mono.downloads.removeAll()
            mono.toast(mono.str(R.string.library_downloads_removed))
        },
        onDismiss = { confirm = false },
        destructive = true,
    )
}
