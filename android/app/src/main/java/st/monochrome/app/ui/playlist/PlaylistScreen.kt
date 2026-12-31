package st.monochrome.app.ui.playlist

import st.monochrome.app.ui.components.SelectableTracks
import st.monochrome.app.ui.components.Quiet
import st.monochrome.app.ui.components.GlassItem
import st.monochrome.app.ui.components.GlassMenu
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.NumberFormat
import st.monochrome.core.smartSupported
import androidx.compose.ui.res.pluralStringResource
import st.monochrome.app.R
import androidx.compose.ui.res.stringResource
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.data.ImportEntry
import st.monochrome.app.data.SavedTrack
import st.monochrome.app.data.UserPlaylist
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.byId
import st.monochrome.app.data.cover
import st.monochrome.app.data.durationMs
import st.monochrome.app.data.images
import st.monochrome.app.data.isSaved
import st.monochrome.app.data.serviceName
import st.monochrome.app.data.shareUrl
import st.monochrome.app.data.trackList
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.ConfirmDialog
import st.monochrome.app.ui.components.DetailScaffold
import st.monochrome.app.ui.components.DownloadButton
import st.monochrome.app.ui.components.Loadable
import st.monochrome.app.ui.mix.RadioMixButtons
import st.monochrome.app.ui.mix.startRadio
import st.monochrome.app.ui.components.LoadingState
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.formatLongDuration
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.rememberAccent

private enum class Ask { None, Edit, Rules, Delete, Share, Login, People }

@Composable
fun PlaylistScreen(id: String, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val state by mono.playlists.state.collectAsStateWithLifecycle()
    val own = state.byId(id)
    var remote by remember(id) { mutableStateOf<Loadable<UserPlaylist?>>(Loadable.Loading) }
    var attempt by remember { mutableStateOf(0) }

    LaunchedEffect(id, own == null, attempt) {
        if (own != null) return@LaunchedEffect
        remote = Loadable.Loading
        remote = runCatching { mono.container.sync.publicPlaylist(id) }
            .fold({ Loadable.Ready(it) }, { Loadable.Failed(it.message?.let(mono::core) ?: mono.str(R.string.playlist_load_failed)) })
    }

    if (own != null) {
        PlaylistContent(own, editable = true, pinned = id in state.pinned, contentPadding = contentPadding)
        return
    }
    when (val r = remote) {
        is Loadable.Loading -> Box(Modifier.fillMaxSize()) { LoadingState() }
        is Loadable.Failed -> Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.Center) {
            MessageState(stringResource(R.string.playlist_load_failed), r.message, action = stringResource(R.string.action_retry), onAction = { attempt++ })
        }
        is Loadable.Ready -> {
            val p = r.value
            if (p == null) Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.Center) {
                MessageState(
                    stringResource(R.string.playlist_not_found_title),
                    stringResource(R.string.playlist_not_found_body),
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    action = stringResource(R.string.playlist_go_back),
                    onAction = mono.back,
                )
            } else PlaylistContent(p, editable = false, pinned = false, contentPadding = contentPadding)
        }
    }
}

private data class Row2(val key: String, val item: SavedTrack)

private fun keyed(tracks: List<SavedTrack>): List<Row2> {
    val seen = HashMap<String, Int>()
    return tracks.map { s ->
        val n = seen.merge(s.track.id, 1, Int::plus) ?: 1
        Row2("t:${s.track.id}#$n", s)
    }
}

@Composable
private fun PlaylistContent(playlist: UserPlaylist, editable: Boolean, pinned: Boolean, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val context = LocalContext.current
    val account by mono.container.account.user.collectAsStateWithLifecycle()
    val library by mono.library.state.collectAsStateWithLifecycle()
    val saved = !editable && library.isSaved("playlist", playlist.id)
    val accent = LocalAccent.current
    val listState = rememberLazyListState()
    val tint by rememberAccent(playlist.cover ?: playlist.images.firstOrNull())
    val tracks = remember(playlist.tracks) { playlist.trackList }
    val rows = remember(playlist.tracks) { keyed(playlist.tracks) }
    var reorder by rememberSaveable { mutableStateOf(false) }
    var ask by remember { mutableStateOf(Ask.None) }
    val order = remember { mutableStateListOf<Row2>() }
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val smart = playlist.smart
    val manual = editable && smart == null
    val shared = playlist.shared
    val mine = shared == null || shared.owner
    val scope = rememberCoroutineScope()
    val tools = rememberPlaylistTools(playlist, manual)
    SelectableTracks(remember(tools.visible, playlist.tracks) { tools.visible.mapNotNull { playlist.tracks.getOrNull(it)?.track } })
    val export = rememberPlaylistExport(playlist)
    val link = playlist.link?.takeIf { manual && shared == null }
    var checking by remember(playlist.id) { mutableStateOf(false) }
    var missing by remember(playlist.id) { mutableStateOf<List<ImportEntry>>(emptyList()) }

    fun check(asked: Boolean) {
        if (checking) return
        checking = asked
        mono.container.scope.launch {
            try {
                val r = mono.container.playlistIO.checkLink(playlist.id, asked)
                val added = r.added.toInt()
                if (added > 0) mono.toast(mono.str(R.string.playlist_link_added, NumberFormat.getInstance().format(added)))
                else if (asked && r.missing.isEmpty()) mono.toast(mono.str(R.string.playlist_link_up_to_date))
                if (asked) missing = r.missing
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (asked) mono.toast(e.message?.let(mono::core) ?: mono.str(R.string.playlist_link_failed))
            } finally {
                if (asked) checking = false
            }
        }
    }

    LaunchedEffect(playlist.id, link?.url) { if (link != null) check(false) }

    LaunchedEffect(playlist.id, playlist.name) {
        mono.library.recordRecent("playlist", playlist.id, playlist.name, "", playlist.cover ?: playlist.images.firstOrNull())
    }

    LaunchedEffect(playlist.id, editable, smart != null) { if (editable && smart != null) mono.playlists.refreshSmart(playlist.id) }

    LaunchedEffect(playlist.tracks) {
        if (dragging == null) {
            order.clear()
            order.addAll(rows)
        }
    }

    fun commit() = mono.playlists.setOrder(playlist.id, order.map { it.item })

    fun share() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "${playlist.name}\n${playlist.shareUrl}")
        }
        context.startActivity(Intent.createChooser(send, null))
    }

    DetailScaffold(playlist.name, listState, threshold = 520) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
            item(key = "header") {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.45f), Mono.Black)))
                        .statusBarsPadding()
                        .padding(start = 20.dp, end = 16.dp, top = 64.dp, bottom = 8.dp),
                ) {
                    PlaylistCover(playlist, Modifier.size(200.dp).align(Alignment.CenterHorizontally), radius = 6.dp)
                    Spacer(Modifier.height(20.dp))
                    Text(playlist.name, style = MaterialTheme.typography.headlineLarge)
                    if (playlist.description.isNotBlank()) Text(
                        playlist.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Mono.Muted,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (editable) {
                            Icon(
                                if (shared != null) Icons.Rounded.Group else if (playlist.isPublic) Icons.Rounded.Public else Icons.Rounded.Lock,
                                null,
                                tint = Mono.Muted,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(
                            buildList {
                                if (shared != null) {
                                    add(stringResource(R.string.collab_label))
                                    add(pluralStringResource(R.plurals.collab_people, shared.members.size, shared.members.size))
                                }
                                if (editable && (shared == null || playlist.isPublic)) add(if (playlist.isPublic) stringResource(R.string.playlist_public) else stringResource(R.string.playlist_private))
                                add(pluralStringResource(R.plurals.common_song_count, tracks.size, tracks.size))
                                if (playlist.durationMs > 0) add(formatLongDuration(playlist.durationMs))
                                if (link != null) add(stringResource(R.string.playlist_link_from, link.serviceName))
                            }.joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Mono.Muted,
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (editable) {
                            IconButton(onClick = { mono.playlists.togglePin(playlist.id) }) {
                                Icon(
                                    if (pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                                    if (pinned) stringResource(R.string.folders_unpin) else stringResource(R.string.playlist_pin),
                                    tint = if (pinned) Mono.Text else Mono.Muted,
                                )
                            }
                            DownloadButton(tracks, playlist.name)
                            IconButton(onClick = {
                                ask = when {
                                    account == null -> Ask.Login
                                    !playlist.isPublic -> if (shared == null) Ask.Share else Ask.People
                                    else -> Ask.None.also { share() }
                                }
                            }) { Icon(Icons.Rounded.Share, stringResource(R.string.action_share), tint = Mono.Muted) }
                            if (link != null && !reorder) IconButton(onClick = { check(true) }, enabled = !checking) {
                                if (checking) CircularProgressIndicator(Modifier.size(18.dp), color = Mono.Muted, strokeWidth = 2.dp)
                                else Icon(Icons.Rounded.Refresh, stringResource(R.string.playlist_link_check), tint = Mono.Muted)
                            }
                            if (!reorder) Box {
                                var more by remember { mutableStateOf(false) }
                                Quiet { IconButton(onClick = { more = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.action_more), tint = Mono.Muted) } }
                                GlassMenu(more, onDismissRequest = { more = false }) {
                                    if (manual) GlassItem(
                                        text = { Text(stringResource(if (shared == null) R.string.collab_action else if (mine) R.string.collab_people_and_link else R.string.collab_people_only)) },
                                        leadingIcon = { Icon(Icons.Rounded.GroupAdd, null) },
                                        onClick = { more = false; ask = Ask.People },
                                    )
                                    if (mine) GlassItem(
                                        text = { Text(stringResource(R.string.playlist_edit_details)) },
                                        leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                                        onClick = { more = false; ask = Ask.Edit },
                                    )
                                    if (smart != null && smartSupported(smart)) GlassItem(
                                        text = { Text(stringResource(R.string.smart_edit_rules)) },
                                        leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null) },
                                        onClick = { more = false; ask = Ask.Rules },
                                    )
                                    if (tracks.isNotEmpty()) GlassItem(
                                        text = { Text(stringResource(R.string.action_start_radio)) },
                                        leadingIcon = { Icon(Icons.Rounded.Radio, null) },
                                        onClick = { more = false; mono.startRadio(tracks, playlist.name, "playlist") },
                                    )
                                    if (manual && tracks.size > 1) GlassItem(
                                        text = { Text(stringResource(R.string.playlist_reorder)) },
                                        leadingIcon = { Icon(Icons.Rounded.SwapVert, null) },
                                        onClick = { more = false; reorder = true },
                                    )
                                    if (link != null) GlassItem(
                                        text = { Text(stringResource(R.string.playlist_link_stop)) },
                                        leadingIcon = { Icon(Icons.Rounded.LinkOff, null) },
                                        onClick = {
                                            more = false
                                            mono.container.playlistIO.stopLink(playlist.id)
                                            mono.toast(mono.str(R.string.playlist_link_stopped))
                                        },
                                    )
                                    if (tracks.isNotEmpty()) PlaylistExportItems { more = false; export(it) }
                                    GlassItem(
                                        text = { Text(stringResource(if (mine) R.string.playlist_delete else R.string.collab_leave)) },
                                        leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                                        onClick = { more = false; ask = Ask.Delete },
                                    )
                                }
                            }
                        } else {
                            IconButton(onClick = {
                                val now = mono.library.toggleSaved(playlist, null)
                                mono.toast(mono.str(if (now) R.string.toast_saved_to_library else R.string.toast_removed_from_library))
                            }) {
                                Icon(
                                    if (saved) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    if (saved) stringResource(R.string.action_remove_from_library) else stringResource(R.string.action_save_to_library),
                                    tint = if (saved) accent else Mono.Muted,
                                )
                            }
                            IconButton(onClick = {
                                val copy = mono.playlists.create(playlist.name, tracks, playlist.description, playlist.cover)
                                mono.toast(mono.str(R.string.playlist_copy_saved))
                                mono.openPlaylist(copy.id)
                            }) { Icon(Icons.Rounded.LibraryAdd, stringResource(R.string.playlist_save_copy), tint = Mono.Muted) }
                            IconButton(onClick = ::share) { Icon(Icons.Rounded.Share, stringResource(R.string.action_share), tint = Mono.Muted) }
                            DownloadButton(tracks, playlist.name)
                            if (tracks.isNotEmpty()) RadioMixButtons("playlist", playlist.name, tracks = tracks)
                        }
                        Spacer(Modifier.weight(1f))
                        if (tracks.isNotEmpty() && !reorder) {
                            IconButton(onClick = { mono.player.play(tracks, shuffle = true, from = playlist.name) }) {
                                Icon(Icons.Rounded.Shuffle, stringResource(R.string.action_shuffle), tint = Mono.Muted, modifier = Modifier.size(26.dp))
                            }
                            Spacer(Modifier.width(8.dp))
                            Box(
                                Modifier.size(56.dp).clip(CircleShape).background(Mono.Text)
                                    .clickable { mono.player.play(tracks, from = playlist.name) },
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Rounded.PlayArrow, stringResource(R.string.action_play), tint = Mono.OnText, modifier = Modifier.size(30.dp)) }
                        }
                        if (reorder) TextButton(onClick = { reorder = false }) { Text(stringResource(R.string.playlist_reorder_done), color = Mono.Text) }
                    }
                }
            }
            if (tracks.isEmpty()) item(key = "empty") {
                MessageState(
                    stringResource(if (editable && !manual) R.string.smart_empty_title else R.string.playlist_empty_title),
                    if (manual) stringResource(R.string.playlist_empty_body) else if (editable) stringResource(R.string.smart_empty_body) else null,
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                )
            }
            if (reorder && manual) {
                itemsIndexed(order, key = { _, r -> r.key }) { _, r ->
                    val isDragging = dragging == r.key
                    EditRow(
                        r.item,
                        modifier = if (isDragging) Modifier.zIndex(1f).graphicsLayer { translationY = dragOffset }.background(Mono.Elevated)
                        else Modifier.animateItem(),
                        handle = Modifier.pointerInput(r.key) {
                            detectDragGestures(
                                onDragStart = { dragging = r.key; dragOffset = 0f },
                                onDragEnd = { dragging = null; dragOffset = 0f; commit() },
                                onDragCancel = { dragging = null; dragOffset = 0f; commit() },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragOffset += amount.y
                                    dragOffset = dragStep(listState, order, r.key, dragOffset)
                                },
                            )
                        },
                        onRemove = {
                            mono.playlists.removeTrack(playlist.id, r.item.track.id, rows.indexOfFirst { it.key == r.key })
                        },
                    )
                }
            } else {
                playlistTrackItems(tools, playlist, manual, mono)
            }
            item(key = "end") { Spacer(Modifier.height(16.dp)) }
        }
    }

    if (missing.isNotEmpty()) MissingSongsDialog(playlist.name, missing) { missing = emptyList() }

    when (ask) {
        Ask.Edit -> PlaylistEditorDialog(playlist, onDismiss = { ask = Ask.None }) { name, description, cover, isPublic ->
            mono.playlists.update(playlist.id, name, description, cover, isPublic)
            ask = Ask.None
        }
        Ask.Rules -> SmartPlaylistDialog(playlist, onDismiss = { ask = Ask.None }) { name, rules ->
            ask = Ask.None
            scope.launch { mono.playlists.editSmart(playlist.id, name, rules) }
        }
        Ask.Delete -> ConfirmDialog(
            stringResource(if (mine) R.string.playlist_delete_title else R.string.collab_leave_title),
            when {
                shared == null -> stringResource(R.string.playlist_delete_body, playlist.name)
                mine -> stringResource(R.string.collab_delete_body, playlist.name)
                else -> stringResource(R.string.collab_leave_body, playlist.name)
            },
            stringResource(if (mine) R.string.action_delete else R.string.collab_leave_confirm),
            onConfirm = {
                ask = Ask.None
                mono.playlists.delete(playlist.id)
                mono.toast(mono.str(if (mine) R.string.playlist_deleted else R.string.collab_left))
                mono.back()
            },
            onDismiss = { ask = Ask.None },
            destructive = true,
        )
        Ask.Share -> ConfirmDialog(
            stringResource(R.string.playlist_make_public_title),
            stringResource(R.string.playlist_make_public_body),
            stringResource(R.string.playlist_make_public),
            onConfirm = {
                ask = Ask.None
                mono.playlists.setPublic(playlist.id, true)
                share()
            },
            onDismiss = { ask = Ask.None },
        )
        Ask.Login -> ConfirmDialog(
            stringResource(R.string.playlist_sign_in_title),
            stringResource(R.string.playlist_sign_in_body),
            stringResource(R.string.action_sign_in),
            onConfirm = {
                ask = Ask.None
                mono.openLogin()
            },
            onDismiss = { ask = Ask.None },
        )
        Ask.People -> CollaborateSheet(playlist, onLeave = { ask = Ask.Delete }, onDismiss = { ask = Ask.None })
        Ask.None -> {}
    }
}

private fun dragStep(listState: LazyListState, order: MutableList<Row2>, key: String, offset: Float): Float {
    val info = listState.layoutInfo
    val current = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return offset
    var result = offset
    val center = current.offset + result + current.size / 2f
    val target = info.visibleItemsInfo.firstOrNull { item ->
        item.key != key && (item.key as? String)?.startsWith("t:") == true &&
            center > item.offset && center < item.offset + item.size
    }
    if (target != null) {
        val from = order.indexOfFirst { it.key == key }
        val to = order.indexOfFirst { it.key == target.key }
        if (from >= 0 && to >= 0) {
            order.add(to, order.removeAt(from))
            result -= (target.offset - current.offset)
        }
    }
    val top = current.offset + result
    val bottom = top + current.size
    val edge = when {
        bottom > info.viewportEndOffset - info.afterContentPadding - 24 -> 18f
        top < info.viewportStartOffset + 120 && listState.canScrollBackward -> -18f
        else -> 0f
    }
    if (edge != 0f) result += listState.dispatchRawDelta(edge)
    return result
}

@Composable
private fun EditRow(item: SavedTrack, modifier: Modifier, handle: Modifier, onRemove: () -> Unit) {
    val t = item.track
    Row(
        modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, stringResource(R.string.action_remove), tint = Mono.Muted) }
        Artwork(t.cover, Modifier.size(44.dp), radius = 4.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.artistLine, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(handle.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.DragHandle, stringResource(R.string.playlist_drag_reorder), tint = Mono.Muted)
        }
    }
}
