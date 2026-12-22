package st.monochrome.app.ui.components

import st.monochrome.app.data.cover
import st.monochrome.app.ui.theme.MonoStyle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.R
import st.monochrome.app.data.Track
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.byId
import st.monochrome.app.data.likedIds
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.DownloadState

enum class Leading { Artwork, Number, Index, None }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    track: Track,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: Leading = Leading.Artwork,
    index: Int = 0,
    showArtist: Boolean = true,
    showDuration: Boolean = false,
) {
    val mono = LocalMono.current
    val playerState by mono.player.state.collectAsStateWithLifecycle()
    val library by mono.library.state.collectAsStateWithLifecycle()
    val isCurrent = playerState.current?.id == track.id
    val accent = LocalAccent.current
    val liked = track.id in library.likedIds
    val downloads by mono.downloads.state.collectAsStateWithLifecycle()
    val download = downloads.byId[track.id]
    val blocked by mono.container.menu.blocked.collectAsStateWithLifecycle()
    val hidden = blocked.hides(track)
    val scope = LocalSelectionScope.current
    val slot = LocalPlaylistSlot.current
    val selecting = scope != null && TrackSelection.scope == scope
    val openMenu = {
        mono.container.menu.slot = slot
        mono.showTrackMenu(track)
    }

    Row(
        modifier.fillMaxWidth()
            .combinedClickable(
                onClick = { if (selecting) TrackSelection.toggle(track) else if (!hidden) onClick() },
                onLongClick = { if (scope != null && !selecting) TrackSelection.begin(scope, track) else if (!selecting) openMenu() },
            )
            .padding(start = 20.dp, end = 4.dp, top = MonoStyle.space(7.dp), bottom = MonoStyle.space(7.dp))
            .alpha(if (selecting || (track.playable && !hidden)) 1f else 0.4f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (leading) {
            Leading.Artwork -> Artwork(track.cover, Modifier.size(48.dp), radius = 4.dp)
            Leading.Number, Leading.Index -> Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                if (isCurrent) EqualizerBars(playerState.isPlaying, accent)
                else Text(
                    (if (leading == Leading.Number) track.trackNumber ?: index + 1 else index + 1).toString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Mono.Muted,
                    textAlign = TextAlign.Start,
                )
            }
            Leading.None -> {}
        }
        if (leading != Leading.None) Spacer(Modifier.width(if (leading == Leading.Artwork) 14.dp else 8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) accent else Mono.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                if (isCurrent && leading == Leading.Artwork) {
                    EqualizerBars(playerState.isPlaying, accent, Modifier.size(12.dp))
                    Spacer(Modifier.width(6.dp))
                }
                if (track.explicit) ExplicitBadge()
                if (liked) {
                    Icon(Icons.Rounded.Favorite, null, tint = accent, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(5.dp))
                }
                when (download?.state) {
                    DownloadState.COMPLETED -> Icon(Icons.Rounded.DownloadForOffline, stringResource(R.string.track_row_downloaded), tint = accent, modifier = Modifier.size(13.dp))
                    DownloadState.DOWNLOADING -> DownloadProgressDot(track.id)
                    DownloadState.QUEUED -> Icon(Icons.Rounded.Schedule, stringResource(R.string.track_row_queued), tint = Mono.Muted, modifier = Modifier.size(13.dp))
                    DownloadState.FAILED -> Icon(Icons.Rounded.ErrorOutline, stringResource(R.string.track_row_download_failed), tint = Mono.Muted, modifier = Modifier.size(13.dp))
                    null -> {}
                }
                if (download != null) Spacer(Modifier.width(5.dp))
                val sub = buildList {
                    if (showArtist) add(track.artistLine)
                    if (showDuration && track.durationMs > 0) add(formatDuration(track.durationMs))
                }.joinToString(" · ")
                if (sub.isNotEmpty()) Text(
                    sub,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Mono.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selecting) SelectionMark(TrackSelection.contains(track))
        else IconButton(onClick = openMenu) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.action_more), tint = Mono.Muted)
        }
    }
}

@Composable
private fun DownloadProgressDot(id: String) {
    val mono = LocalMono.current
    val progress by mono.downloads.progress.collectAsStateWithLifecycle()
    val p = progress[id]
    val fraction = if (p != null && p.total > 0) (p.bytes.toFloat() / p.total).coerceIn(0f, 1f) else 0f
    CircularProgressIndicator(
        progress = { fraction },
        modifier = Modifier.size(12.dp),
        color = LocalAccent.current,
        trackColor = Mono.Line,
        strokeWidth = 1.5.dp,
    )
}
