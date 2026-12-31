package st.monochrome.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.ArrowCircleDown
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.R
import st.monochrome.app.data.PlaylistSlot
import st.monochrome.app.data.Track
import st.monochrome.app.data.likedIds
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.theme.Mono

object TrackSelection {
    var scope by mutableStateOf<String?>(null)
        private set
    val tracks = mutableStateListOf<Track>()
    internal val lists = mutableStateMapOf<String, List<Track>>()

    fun contains(t: Track): Boolean = tracks.any { it.id == t.id }

    fun begin(scope: String, track: Track) {
        tracks.clear()
        tracks.add(track)
        this.scope = scope
    }

    fun toggle(t: Track) {
        val i = tracks.indexOfFirst { it.id == t.id }
        if (i >= 0) {
            tracks.removeAt(i)
            if (tracks.isEmpty()) clear()
        } else {
            tracks.add(t)
        }
    }

    fun canSelectAll(): Boolean {
        val list = lists[scope] ?: return false
        val picked = tracks.mapTo(HashSet()) { it.id }
        return list.any { it.id !in picked }
    }

    fun selectAll() {
        val list = lists[scope] ?: return
        val all = (list + tracks).distinctBy { it.id }
        tracks.clear()
        tracks.addAll(all)
    }

    fun clear() {
        scope = null
        tracks.clear()
    }

    fun end(scope: String) {
        if (this.scope == scope) clear()
    }
}

val LocalSelectionScope = compositionLocalOf<String?> { null }
val LocalPlaylistSlot = compositionLocalOf<PlaylistSlot?> { null }

@Composable
fun TrackSelectable(scope: String, content: @Composable () -> Unit) {
    DisposableEffect(scope) { onDispose { TrackSelection.end(scope) } }
    CompositionLocalProvider(LocalSelectionScope provides scope, content = content)
}

@Composable
fun SelectableTracks(tracks: List<Track>) {
    val scope = LocalSelectionScope.current ?: return
    DisposableEffect(scope, tracks) {
        TrackSelection.lists[scope] = tracks
        onDispose { if (TrackSelection.lists[scope] === tracks) TrackSelection.lists.remove(scope) }
    }
}

@Composable
fun PlaylistSlotProvider(slot: PlaylistSlot?, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPlaylistSlot provides slot, content = content)
}

@Composable
fun SelectionBar() {
    val mono = LocalMono.current
    val library by mono.library.state.collectAsStateWithLifecycle()
    val tracks = TrackSelection.tracks.toList()
    AnimatedVisibility(
        visible = TrackSelection.scope != null,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
    ) {
        val allLiked = tracks.isNotEmpty() && tracks.all { it.id in library.likedIds }
        fun run(block: () -> Unit) {
            block()
            TrackSelection.clear()
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 6.dp)
                .clip(RoundedCornerShape(16.dp)).background(Mono.Raised).padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(R.plurals.selection_count, tracks.size, tracks.size),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                val more by remember { derivedStateOf(TrackSelection::canSelectAll) }
                if (more) TextButton(onClick = TrackSelection::selectAll) { Text(stringResource(R.string.selection_all), color = Mono.Text) }
                TextButton(onClick = TrackSelection::clear) { Text(stringResource(R.string.action_clear), color = Mono.Muted) }
            }
            Row(Modifier.fillMaxWidth()) {
                BarItem(Icons.Rounded.PlayArrow, stringResource(R.string.action_play)) { run { mono.player.play(tracks) } }
                BarItem(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.common_add_to_queue)) {
                    run {
                        if (mono.container.party.blocked()) return@run
                        mono.player.addToQueue(tracks)
                        mono.toast(mono.plural(R.plurals.selection_added_to_queue, tracks.size, tracks.size))
                    }
                }
                BarItem(Icons.AutoMirrored.Rounded.PlaylistAdd, stringResource(R.string.action_add_to_playlist)) { run { mono.addToPlaylist(tracks) } }
                BarItem(Icons.Rounded.ArrowCircleDown, stringResource(R.string.action_download)) { run { mono.download(tracks.filter { it.playable }) } }
                BarItem(if (allLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, stringResource(if (allLiked) R.string.selection_unlike else R.string.selection_like)) {
                    run {
                        mono.library.setLiked(tracks, !allLiked)
                        mono.toast(mono.str(if (allLiked) R.string.common_removed_from_liked else R.string.common_added_to_liked))
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.BarItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, tint = Mono.Text, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = Mono.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SelectionMark(on: Boolean) {
    Icon(
        if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
        stringResource(if (on) R.string.selection_selected else R.string.selection_not_selected),
        tint = if (on) Mono.Text else Mono.Muted,
        modifier = Modifier.padding(12.dp).size(24.dp),
    )
}
