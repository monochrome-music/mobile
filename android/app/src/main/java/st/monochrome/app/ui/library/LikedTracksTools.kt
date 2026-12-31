package st.monochrome.app.ui.library

import st.monochrome.app.ui.components.SelectableTracks
import st.monochrome.app.ui.playlist.rememberPlaylistExport
import st.monochrome.app.ui.playlist.PlaylistExportItems
import st.monochrome.app.ui.mix.startRadio
import st.monochrome.app.ui.components.Quiet
import st.monochrome.app.ui.components.GlassMenu
import st.monochrome.app.ui.components.GlassItem
import st.monochrome.app.data.UserPlaylist
import st.monochrome.app.data.SavedTrack
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.foundation.layout.Box
import st.monochrome.app.data.cover
import st.monochrome.app.ui.theme.MonoStyle
import androidx.compose.ui.res.pluralStringResource
import st.monochrome.app.R
import androidx.compose.ui.res.stringResource
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.ArrowCircleDown
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.data.PlaylistIO
import st.monochrome.app.data.Track
import st.monochrome.app.data.active
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.byId
import st.monochrome.app.data.summaryOf
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.MediaCard
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.PillButton
import st.monochrome.app.ui.components.TrackRow
import st.monochrome.app.ui.playlist.InlineSearchField
import st.monochrome.app.ui.theme.Mono

@Composable
fun LikedTracksList(liked: List<SavedTrack>, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val from = stringResource(R.string.liked_play_source)
    val tracks = remember(liked) { liked.map { it.track } }
    val export = rememberPlaylistExport(remember(liked, from) { UserPlaylist(id = "liked", name = from, tracks = liked) })
    val prefs = LocalContext.current.getSharedPreferences("ui", Context.MODE_PRIVATE)
    var cards by remember { mutableStateOf(prefs.getBoolean("liked_cards", false)) }
    var query by rememberSaveable { mutableStateOf("") }
    val q = query.trim()
    val shown = remember(tracks, q) { if (q.isEmpty()) tracks else PlaylistIO.filter(tracks, q).map { tracks[it] } }
    SelectableTracks(shown)

    if (tracks.isEmpty()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
            item(key = "empty") {
                MessageState(stringResource(R.string.liked_empty_title), stringResource(R.string.liked_empty_body), icon = Icons.Rounded.FavoriteBorder)
            }
        }
        return
    }

    val header: @Composable (Modifier) -> Unit = { m ->
        LikedHeader(tracks, query, { query = it }, cards, m, export) {
            cards = !cards
            prefs.edit().putBoolean("liked_cards", cards).apply()
        }
    }
    val noMatch: @Composable () -> Unit = {
        Text(
            stringResource(R.string.liked_no_match),
            style = MaterialTheme.typography.bodyMedium,
            color = Mono.Muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
        )
    }

    if (cards) {
        LazyVerticalGrid(
            GridCells.Adaptive(MonoStyle.card(150.dp)),
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = contentPadding.calculateTopPadding(), bottom = contentPadding.calculateBottomPadding() + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "header", span = { GridItemSpan(maxLineSpan) }) { header(Modifier) }
            if (shown.isEmpty()) item(key = "nomatch", span = { GridItemSpan(maxLineSpan) }) { noMatch() }
            itemsIndexed(shown, key = { _, t -> t.id }) { i, t ->
                MediaCard(t.title, t.artistLine, t.cover, onClick = { mono.player.play(shown, i, from = from) }, modifier = Modifier.fillMaxWidth())
            }
        }
    } else {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
            item(key = "header") { header(Modifier.padding(horizontal = 20.dp)) }
            if (shown.isEmpty()) item(key = "nomatch") { noMatch() }
            itemsIndexed(shown, key = { _, t -> t.id }) { i, t ->
                TrackRow(t, onClick = { mono.player.play(shown, i, from = from) })
            }
        }
    }
}

@Composable
private fun LikedHeader(tracks: List<Track>, query: String, onQuery: (String) -> Unit, cards: Boolean, modifier: Modifier, onExport: (Boolean) -> Unit, onToggle: () -> Unit) {
    val mono = LocalMono.current
    val from = stringResource(R.string.liked_play_source)
    val downloads by mono.downloads.state.collectAsStateWithLifecycle()
    val playable = remember(tracks) { tracks.filter { it.playable } }
    val s = remember(downloads, playable) { downloads.summaryOf(playable) }
    val done = s.total > 0 && s.completed == s.total
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                pluralStringResource(R.plurals.common_song_count, tracks.size, tracks.size),
                style = MaterialTheme.typography.bodyMedium,
                color = Mono.Muted,
                modifier = Modifier.weight(1f),
            )
            PillButton(stringResource(R.string.action_shuffle), icon = Icons.Rounded.Shuffle) { mono.player.play(tracks, shuffle = true, from = from) }
            PillButton(stringResource(R.string.action_play), filled = true, icon = Icons.Rounded.PlayArrow) { mono.player.play(tracks, from = from) }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            InlineSearchField(query, onQuery, stringResource(R.string.liked_search_hint), Modifier.weight(1f))
            IconButton(onClick = onToggle) {
                Icon(
                    if (cards) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                    if (cards) stringResource(R.string.liked_list_view) else stringResource(R.string.liked_card_view),
                    tint = Mono.Muted,
                )
            }
            Box {
                var more by remember { mutableStateOf(false) }
                Quiet { IconButton(onClick = { more = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.action_more), tint = Mono.Muted) } }
                GlassMenu(more, onDismissRequest = { more = false }) {
                    GlassItem(
                        text = { Text(stringResource(R.string.action_start_radio)) },
                        leadingIcon = { Icon(Icons.Rounded.Radio, null) },
                        onClick = { more = false; mono.startRadio(tracks.shuffled(), from, "playlist") },
                    )
                    PlaylistExportItems { more = false; onExport(it) }
                }
            }
        }
        Row(Modifier.padding(top = 4.dp, bottom = 8.dp)) {
            when {
                s.pending > 0 -> PillButton(stringResource(R.string.liked_downloading), icon = Icons.Rounded.Stop) {
                    mono.downloads.cancel(playable.map { it.id }.filter { downloads.byId[it]?.active == true })
                }
                done -> PillButton(stringResource(R.string.liked_downloaded), icon = Icons.Rounded.DownloadForOffline) { mono.toast(mono.str(R.string.liked_all_downloaded)) }
                else -> PillButton(stringResource(R.string.liked_download_all), icon = Icons.Rounded.ArrowCircleDown) {
                    mono.download(playable)
                }
            }
        }
    }
}
