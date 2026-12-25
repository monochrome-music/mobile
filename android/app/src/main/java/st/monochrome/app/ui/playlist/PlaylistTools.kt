package st.monochrome.app.ui.playlist

import st.monochrome.app.ui.components.Quiet
import st.monochrome.app.ui.components.GlassItem
import st.monochrome.app.ui.components.GlassMenu
import st.monochrome.app.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import st.monochrome.app.data.PlaylistIO
import st.monochrome.app.data.PlaylistSort
import st.monochrome.app.data.SavedTrack
import st.monochrome.app.data.Track
import st.monochrome.app.data.UserPlaylist
import st.monochrome.app.data.labelRes
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.MonoActions
import st.monochrome.app.ui.components.TrackRow
import st.monochrome.app.ui.components.PlaylistSlotProvider
import st.monochrome.app.data.PlaylistSlot
import st.monochrome.app.ui.theme.Mono

@Stable
class PlaylistTools internal constructor(private val tracks: State<List<SavedTrack>>, sort: PlaylistSort) {
    var query by mutableStateOf("")
    var sort by mutableStateOf(sort)
    var suggestions by mutableStateOf<List<Track>>(emptyList())
    var loading by mutableStateOf(false)
    var refresh by mutableIntStateOf(0)

    val visible: List<Int> by derivedStateOf {
        val q = query.trim()
        val t = tracks.value
        if (sort == PlaylistSort.CUSTOM && q.isEmpty()) t.indices.toList() else PlaylistIO.order(t, sort, q)
    }
}

@Composable
fun rememberPlaylistTools(playlist: UserPlaylist, editable: Boolean): PlaylistTools {
    val mono = LocalMono.current
    val io = mono.container.playlistIO
    val tracks = rememberUpdatedState(playlist.tracks)
    val tools = remember(playlist.id) { PlaylistTools(tracks, io.sort(playlist.id)) }
    val empty = playlist.tracks.isEmpty()
    LaunchedEffect(playlist.id, editable, empty, tools.refresh) {
        if (!editable || empty) {
            tools.suggestions = emptyList()
            return@LaunchedEffect
        }
        tools.loading = true
        if (tools.refresh > 0) tools.suggestions = emptyList()
        val seeds = tracks.value.map { it.track }
        val exclude = seeds.map { it.id }.toSet()
        val found = runCatching { mono.container.recommendations.similarTo(seeds.shuffled().take(10), exclude, 20) }.getOrDefault(emptyList())
        tools.suggestions = found.filter { it.id !in exclude }
        tools.loading = false
    }
    return tools
}

@Composable
fun InlineSearchField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    Row(
        modifier.height(40.dp).clip(CircleShape).background(Mono.Elevated).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = Mono.Muted, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(placeholder, color = Mono.Faint, style = MaterialTheme.typography.bodyMedium)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Mono.Text),
                cursorBrush = SolidColor(Mono.Text),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) IconButton(onClick = { onChange("") }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Rounded.Close, stringResource(R.string.playlist_clear_search), tint = Mono.Muted, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun PlaylistToolbar(tools: PlaylistTools, playlistId: String) {
    val mono = LocalMono.current
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InlineSearchField(tools.query, { tools.query = it }, stringResource(R.string.playlist_search_hint), Modifier.weight(1f))
        Box {
            var open by remember { mutableStateOf(false) }
            Quiet {
                IconButton(onClick = { open = true }) {
                    Icon(
                        Icons.AutoMirrored.Rounded.Sort,
                        stringResource(R.string.playlist_sort_description, stringResource(tools.sort.labelRes)),
                        tint = if (tools.sort == PlaylistSort.CUSTOM) Mono.Muted else Mono.Text,
                    )
                }
            }
            GlassMenu(open, onDismissRequest = { open = false }) {
                PlaylistSort.entries.forEach { s ->
                    GlassItem(
                        text = { Text(stringResource(s.labelRes)) },
                        trailingIcon = { if (s == tools.sort) Icon(Icons.Rounded.Check, null, tint = Mono.Text) },
                        onClick = {
                            open = false
                            tools.sort = s
                            mono.container.playlistIO.setSort(playlistId, s)
                        },
                    )
                }
            }
        }
    }
}

fun LazyListScope.playlistTrackItems(tools: PlaylistTools, playlist: UserPlaylist, editable: Boolean, mono: MonoActions) {
    val saved = playlist.tracks
    if (saved.isEmpty()) return
    item(key = "p:tools") { PlaylistToolbar(tools, playlist.id) }
    val visible = tools.visible.filter { it < saved.size }
    val list = visible.map { saved[it].track }
    items(visible.size, key = { "p:${visible[it]}:${saved[visible[it]].track.id}" }) { pos ->
        val i = visible[pos]
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlaylistSlotProvider(if (editable) PlaylistSlot(playlist.id, i) else null) {
                TrackRow(saved[i].track, onClick = { mono.player.play(list, pos, from = playlist.name) }, modifier = Modifier.weight(1f))
            }
            if (editable) AddedBy(playlist, saved[i].track.id)
            if (editable) IconButton(onClick = {
                mono.playlists.removeTrack(playlist.id, saved[i].track.id, i)
                mono.toast(mono.str(R.string.playlist_removed))
            }) { Icon(Icons.Rounded.RemoveCircleOutline, stringResource(R.string.playlist_remove_track), tint = Mono.Muted) }
        }
    }
    if (visible.isEmpty()) item(key = "p:nomatch") {
        Text(
            stringResource(R.string.liked_no_match),
            style = MaterialTheme.typography.bodyMedium,
            color = Mono.Muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 32.dp),
        )
    }
    if (!editable) return
    item(key = "p:recHeader") {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 28.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.playlist_recommended_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.playlist_recommended_subtitle), style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
            }
            IconButton(onClick = { tools.refresh++ }, enabled = !tools.loading) {
                Icon(Icons.Rounded.Refresh, stringResource(R.string.playlist_recommended_refresh), tint = Mono.Muted)
            }
        }
    }
    val suggestions = tools.suggestions
    if (suggestions.isEmpty()) item(key = "p:recEmpty") {
        Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
            if (tools.loading) CircularProgressIndicator(color = Mono.Muted, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
            else Text(stringResource(R.string.playlist_recommended_empty), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
    }
    items(suggestions.size, key = { "p:s:${suggestions[it].id}" }) { pos ->
        val t = suggestions[pos]
        Row(verticalAlignment = Alignment.CenterVertically) {
            TrackRow(t, onClick = { mono.player.play(suggestions, pos, from = playlist.name) }, modifier = Modifier.weight(1f))
            IconButton(onClick = {
                val added = mono.playlists.addTracks(playlist.id, listOf(t))
                tools.suggestions = tools.suggestions.filter { it.id != t.id }
                mono.toast(if (added > 0) mono.str(R.string.playlist_added_track, t.title) else mono.str(R.string.playlist_already_in_playlist))
            }) { Icon(Icons.Rounded.AddCircleOutline, stringResource(R.string.playlist_add_to_this), tint = Mono.Muted) }
        }
    }
}

@Composable
fun rememberPlaylistExport(playlist: UserPlaylist): (Boolean) -> Unit {
    val mono = LocalMono.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(playlist)
    fun write(uri: android.net.Uri?, json: Boolean) {
        if (uri == null) return
        val p = current
        if (p.tracks.any { it.track.albumId != null }) mono.toast(mono.str(R.string.playlist_export_fetching))
        scope.launch {
            try {
                val content = mono.container.playlistIO.export(p, json)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) } ?: error("No output")
                }
                mono.toast(mono.str(R.string.playlist_exported))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mono.toast(mono.str(R.string.playlist_export_failed))
            }
        }
    }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { write(it, false) }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { write(it, true) }
    return { asJson ->
        if (asJson) json.launch(PlaylistIO.fileName(current.name, "json")) else csv.launch(PlaylistIO.fileName(current.name, "csv"))
    }
}

@Composable
fun PlaylistExportItems(onExport: (Boolean) -> Unit) {
    GlassItem(
        text = { Text(stringResource(R.string.playlist_export_csv)) },
        leadingIcon = { Icon(Icons.Rounded.TableChart, null) },
        onClick = { onExport(false) },
    )
    GlassItem(
        text = { Text(stringResource(R.string.playlist_export_json)) },
        leadingIcon = { Icon(Icons.Rounded.DataObject, null) },
        onClick = { onExport(true) },
    )
}
