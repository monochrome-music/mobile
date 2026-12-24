package st.monochrome.app.ui.library

import st.monochrome.app.ui.components.GlassPage
import st.monochrome.app.ui.components.GlassTop
import st.monochrome.app.ui.components.GlassAction
import st.monochrome.app.ui.components.GlassActions
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.res.pluralStringResource
import st.monochrome.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.data.SyncShapes
import st.monochrome.app.data.UserFolder
import st.monochrome.app.data.UserPlaylist
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.byId
import st.monochrome.app.data.cover
import st.monochrome.app.data.folder
import st.monochrome.app.data.folderOf
import st.monochrome.app.data.isAlbums
import st.monochrome.app.data.playlistFolders
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.ConfirmDialog
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.ui.components.PillButton
import st.monochrome.app.ui.search.ListRow
import st.monochrome.app.ui.playlist.PlaylistCover
import st.monochrome.app.ui.playlist.playlistSubtitle
import st.monochrome.app.ui.theme.Mono

@Composable
fun folderSubtitle(f: UserFolder): String =
    stringResource(R.string.folders_subtitle, folderCount(f))

@Composable
private fun folderCount(f: UserFolder): String =
    if (f.isAlbums) pluralStringResource(R.plurals.common_album_count, f.albums.size, f.albums.size)
    else pluralStringResource(R.plurals.common_playlist_count, f.playlists.size, f.playlists.size)

@Composable
fun FolderCover(folder: UserFolder, modifier: Modifier = Modifier) {
    if (folder.cover != null) Artwork(folder.cover, modifier, radius = 4.dp)
    else Box(modifier.clip(RoundedCornerShape(4.dp)).background(Mono.Elevated), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Folder, null, tint = Mono.Muted, modifier = Modifier.size(28.dp))
    }
}

@Composable
fun FolderCard(folder: UserFolder, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onClick)) {
        FolderCover(folder, Modifier.fillMaxWidth().aspectRatio(1f))
        Text(folder.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(folderCount(folder), style = MaterialTheme.typography.bodySmall, color = Mono.Muted, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
fun FolderRow(folder: UserFolder, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FolderCover(folder, Modifier.size(56.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(folder.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(folderSubtitle(folder), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlaylistMenuRow(playlist: UserPlaylist, pinned: Boolean, onClick: () -> Unit, onMenu: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onMenu).padding(start = 20.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlaylistCover(playlist, Modifier.size(56.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(playlist.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (pinned) {
                    Icon(Icons.Rounded.PushPin, null, tint = Mono.Text, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(playlistSubtitle(playlist), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, maxLines = 1)
            }
        }
        IconButton(onClick = onMenu) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.action_more), tint = Mono.Muted) }
    }
}

@Composable
private fun SheetAction(text: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Mono.Text, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistMenuSheet(playlistId: String, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val state by mono.playlists.state.collectAsStateWithLifecycle()
    val playlist = state.byId(playlistId)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var picking by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(playlist == null) { if (playlist == null) onDismiss() }
    if (playlist == null) return
    val current = state.folderOf(playlist.id)
    val pinned = playlist.id in state.pinned

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = Mono.Raised, dragHandle = null) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                PlaylistCover(playlist, Modifier.size(48.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(playlist.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        current?.let { stringResource(R.string.folders_in_folder, it.name) } ?: playlistSubtitle(playlist),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Mono.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            HorizontalDivider(color = Mono.Divider)
            if (!picking) {
                SheetAction(if (pinned) stringResource(R.string.folders_unpin) else stringResource(R.string.folders_pin_to_top), if (pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin) {
                    mono.playlists.togglePin(playlist.id)
                    onDismiss()
                }
                SheetAction(if (current == null) stringResource(R.string.folders_move_to_folder) else stringResource(R.string.folders_move_to_another_folder), Icons.AutoMirrored.Rounded.DriveFileMove) {
                    picking = true
                }
                if (current != null) SheetAction(stringResource(R.string.folders_remove_from, current.name), Icons.Rounded.FolderOff) {
                    mono.playlists.moveToFolder(playlist.id, null)
                    mono.toast(mono.str(R.string.folders_removed_from, current.name))
                    onDismiss()
                }
            } else {
                Text(
                    stringResource(R.string.folders_move_to_folder),
                    style = MaterialTheme.typography.labelLarge,
                    color = Mono.Muted,
                    modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp),
                )
                SheetAction(stringResource(R.string.library_new_folder), Icons.Rounded.CreateNewFolder) { creating = true }
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(state.playlistFolders, key = { it.id }) { f ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (f.id != current?.id) {
                                    mono.playlists.moveToFolder(playlist.id, f.id)
                                    mono.toast(mono.str(R.string.folders_moved_to, f.name))
                                }
                                onDismiss()
                            }.padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FolderCover(f, Modifier.size(44.dp))
                            Spacer(Modifier.width(14.dp))
                            Text(f.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (f.id == current?.id) Icon(Icons.Rounded.Check, null, tint = Mono.Text)
                        }
                    }
                }
            }
        }
    }

    if (creating) FolderDialog(null, onDismiss = { creating = false }) { name, cover ->
        val f = mono.playlists.createFolder(name, cover)
        mono.playlists.moveToFolder(playlist.id, f.id)
        mono.toast(mono.str(R.string.folders_moved_to, f.name))
        creating = false
        onDismiss()
    }
}

@Composable
fun FolderDialog(initial: UserFolder?, onDismiss: () -> Unit, onSave: (name: String, cover: String?) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial?.name ?: "") }
    var cover by rememberSaveable { mutableStateOf(initial?.cover ?: "") }
    val coverInvalid = cover.isNotBlank() && !SyncShapes.isUrl(cover.trim())
    val canSave = name.isNotBlank() && !coverInvalid
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Mono.Raised,
        titleContentColor = Mono.Text,
        title = { Text(if (initial == null) stringResource(R.string.library_new_folder) else stringResource(R.string.folders_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MonoTextField(
                    name, { name = it.take(100) }, stringResource(R.string.folders_field_name),
                    Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                )
                MonoTextField(
                    cover, { cover = it }, stringResource(R.string.folders_field_cover_url),
                    Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    isError = coverInvalid,
                    supportingText = if (coverInvalid) stringResource(R.string.folders_cover_url_invalid) else stringResource(R.string.folders_field_optional),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = canSave, onClick = { onSave(name, cover.trim().ifEmpty { null }) }) {
                Text(if (initial == null) stringResource(R.string.folders_create) else stringResource(R.string.action_save), color = if (canSave) Mono.Text else Mono.Faint)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = Mono.Muted) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddToFolderSheet(folder: UserFolder, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val state by mono.playlists.state.collectAsStateWithLifecycle()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val candidates = remember(state.playlists, folder.playlists) {
        state.playlists.filterNot { it.id in folder.playlists }.sortedByDescending { it.updatedAt }
    }
    val chosen = remember { mutableStateListOf<String>() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = Mono.Raised, dragHandle = null) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.folders_add_to, folder.name), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                TextButton(enabled = chosen.isNotEmpty(), onClick = {
                    mono.playlists.addToFolder(folder.id, chosen.toList())
                    onDismiss()
                }) { Text(stringResource(R.string.folders_add), color = if (chosen.isNotEmpty()) Mono.Text else Mono.Faint) }
            }
            HorizontalDivider(color = Mono.Divider)
            if (candidates.isEmpty()) Text(
                stringResource(R.string.folders_all_in_folder),
                style = MaterialTheme.typography.bodyMedium,
                color = Mono.Muted,
                modifier = Modifier.padding(20.dp),
            )
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(candidates, key = { it.id }) { p ->
                    val on = p.id in chosen
                    val elsewhere = state.folderOf(p.id)
                    Row(
                        Modifier.fillMaxWidth().clickable { if (on) chosen.remove(p.id) else chosen.add(p.id) }.padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlaylistCover(p, Modifier.size(48.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                elsewhere?.let { stringResource(R.string.folders_in_folder, it.name) } ?: playlistSubtitle(p),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Mono.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Box(
                            Modifier.size(24.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Mono.Text else Mono.Elevated),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (on) Icon(Icons.Rounded.Check, null, tint = Mono.Black, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderAlbumsSheet(folder: UserFolder, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val lib by mono.library.state.collectAsStateWithLifecycle()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val chosen = remember { mutableStateListOf<String>().apply { addAll(folder.albums) } }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = Mono.Raised, dragHandle = null) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.folders_add_to, folder.name), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    mono.playlists.setFolderAlbums(folder.id, chosen.toList())
                    onDismiss()
                }) { Text(stringResource(R.string.action_save), color = Mono.Text) }
            }
            HorizontalDivider(color = Mono.Divider)
            if (lib.albums.isEmpty()) Text(
                stringResource(R.string.library_albums_empty_title),
                style = MaterialTheme.typography.bodyMedium,
                color = Mono.Muted,
                modifier = Modifier.padding(20.dp),
            )
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(lib.albums, key = { it.album.id }) { s ->
                    val on = s.album.id in chosen
                    ListRow(s.album.cover, s.album.title, s.album.artistLine, trailing = {
                        Box(
                            Modifier.padding(end = 12.dp).size(24.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Mono.Text else Mono.Elevated),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (on) Icon(Icons.Rounded.Check, null, tint = Mono.Black, modifier = Modifier.size(16.dp))
                        }
                    }) { if (on) chosen.remove(s.album.id) else chosen.add(s.album.id) }
                }
            }
        }
    }
}

private enum class FolderAsk { None, Edit, Delete, Add }

@Composable
fun FolderView(folderId: String, contentPadding: PaddingValues, onBack: () -> Unit) {
    val mono = LocalMono.current
    val state by mono.playlists.state.collectAsStateWithLifecycle()
    val folder = state.folder(folderId)
    var ask by remember { mutableStateOf(FolderAsk.None) }
    var menu by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(folder == null) { if (folder == null) onBack() }
    if (folder == null) return
    val lib by mono.library.state.collectAsStateWithLifecycle()
    val lists = remember(folder.playlists, state.playlists) { folder.playlists.mapNotNull(state::byId) }
    val albums = remember(folder.albums, lib.albums) {
        val byId = lib.albums.associateBy { it.album.id }
        folder.albums.mapNotNull { byId[it]?.album }
    }

    val list = rememberLazyListState()
    GlassPage(
        folder.name,
        onBack = onBack,
        scrolled = { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 240 },
        actions = {
            GlassActions(
                GlassAction(Icons.Rounded.Edit, stringResource(R.string.folders_edit)) { ask = FolderAsk.Edit },
                GlassAction(Icons.Rounded.Delete, stringResource(R.string.folders_delete)) { ask = FolderAsk.Delete },
            )
        },
    ) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = contentPadding) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth()) {
                    GlassTop()
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        FolderCover(folder, Modifier.size(96.dp))
                        Spacer(Modifier.width(18.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.folders_label), style = MaterialTheme.typography.labelLarge, color = Mono.Muted)
                            Text(folder.name, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (folder.isAlbums) pluralStringResource(R.plurals.common_album_count, albums.size, albums.size)
                                else pluralStringResource(R.plurals.common_playlist_count, lists.size, lists.size),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Mono.Muted,
                            )
                        }
                    }
                    PillButton(stringResource(if (folder.isAlbums) R.string.folders_add else R.string.folders_add_playlists), Modifier.padding(start = 20.dp, top = 4.dp, bottom = 12.dp), icon = Icons.Rounded.Add) {
                        ask = FolderAsk.Add
                    }
                }
            }
            if (if (folder.isAlbums) albums.isEmpty() else lists.isEmpty()) item(key = "empty") {
                MessageState(
                    stringResource(R.string.folders_empty_title),
                    if (folder.isAlbums) null else stringResource(R.string.folders_empty_body),
                    icon = Icons.Rounded.Folder,
                )
            }
            if (folder.isAlbums) items(albums, key = { it.id }) { a -> ListRow(a.cover, a.title, a.artistLine) { mono.open(a) } }
            else items(lists, key = { it.id }) { p ->
                PlaylistMenuRow(p, pinned = p.id in state.pinned, onClick = { mono.openPlaylist(p.id) }, onMenu = { menu = p.id })
            }
        }
    }

    menu?.let { id -> PlaylistMenuSheet(id) { menu = null } }
    when (ask) {
        FolderAsk.Edit -> FolderDialog(folder, onDismiss = { ask = FolderAsk.None }) { name, cover ->
            mono.playlists.updateFolder(folder.id, name, cover)
            ask = FolderAsk.None
        }
        FolderAsk.Delete -> ConfirmDialog(
            title = stringResource(R.string.folders_delete_title),
            body = if (folder.isAlbums) folder.name else stringResource(R.string.folders_delete_body, folder.name),
            confirm = stringResource(R.string.action_delete),
            destructive = true,
            onConfirm = {
                ask = FolderAsk.None
                mono.playlists.deleteFolder(folder.id)
                onBack()
            },
            onDismiss = { ask = FolderAsk.None },
        )
        FolderAsk.Add -> if (folder.isAlbums) FolderAlbumsSheet(folder) { ask = FolderAsk.None } else AddToFolderSheet(folder) { ask = FolderAsk.None }
        FolderAsk.None -> {}
    }
}
