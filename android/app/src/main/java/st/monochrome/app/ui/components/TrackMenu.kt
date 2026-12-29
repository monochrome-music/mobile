package st.monochrome.app.ui.components

import androidx.compose.material.icons.rounded.Group
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ArrowCircleDown
import androidx.compose.material.icons.rounded.AutoAwesomeMotion
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import st.monochrome.app.R
import st.monochrome.app.data.CoverTarget
import st.monochrome.app.data.Radio as RadioApi
import st.monochrome.app.data.Track
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.isUnreleased
import st.monochrome.app.data.byId
import st.monochrome.app.data.cover
import st.monochrome.app.data.likedIds
import st.monochrome.app.ui.CoverRows
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.mix.startRadio
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.CoverKind
import st.monochrome.core.DownloadState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackMenuSheet(track: Track, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val context = LocalContext.current
    val library by mono.library.state.collectAsStateWithLifecycle()
    val liked = track.id in library.likedIds
    val party by mono.container.party.state.collectAsStateWithLifecycle()
    val downloads by mono.downloads.state.collectAsStateWithLifecycle()
    val download = downloads.byId[track.id]
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var loadingAlbum by remember { mutableStateOf(false) }

    fun act(block: () -> Unit) {
        block()
        onDismiss()
    }

    GlassSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
            Row(Modifier.clickable { act { mono.openTrack(track.id) } }.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(track.cover, Modifier.size(52.dp), radius = 4.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artistLine, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(color = Mono.Divider)
            Spacer(Modifier.height(6.dp))
            MenuItem(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, stringResource(if (liked) R.string.common_remove_from_liked else R.string.common_add_to_liked)) {
                act { mono.library.toggleLike(track) }
            }
            MenuItem(Icons.Rounded.AddCircleOutline, stringResource(R.string.track_menu_add_to_playlist)) {
                act { mono.addToPlaylist(listOf(track)) }
            }
            val albumId = track.albumId
            if (albumId != null) MenuItem(Icons.Rounded.LibraryAdd, stringResource(if (loadingAlbum) R.string.track_menu_loading_album else R.string.track_menu_add_album_to_playlist)) {
                if (!loadingAlbum) {
                    loadingAlbum = true
                    scope.launch {
                        val page = runCatching { mono.container.catalog.album(albumId) }.getOrNull()
                        loadingAlbum = false
                        if (page == null || page.tracks.isEmpty()) mono.toast(mono.str(R.string.track_menu_album_load_failed))
                        else act { mono.addToPlaylist(page.tracks) }
                    }
                }
            }
            if (track.playable && download == null) MenuItem(Icons.Rounded.ArrowCircleDown, stringResource(R.string.action_download)) {
                act { mono.download(listOf(track)) }
            }
            if (track.playable && download?.state == DownloadState.FAILED) MenuItem(Icons.Rounded.Refresh, stringResource(R.string.track_menu_retry_download)) {
                act { mono.download(listOf(track)) }
            }
            when (download?.state) {
                DownloadState.COMPLETED, DownloadState.FAILED -> MenuItem(Icons.Rounded.DownloadForOffline, stringResource(R.string.download_button_remove)) {
                    act { mono.downloads.remove(listOf(track.id)); mono.toast(mono.str(R.string.track_menu_download_removed)) }
                }
                DownloadState.QUEUED, DownloadState.DOWNLOADING -> MenuItem(Icons.Rounded.Close, stringResource(R.string.download_button_cancel)) {
                    act { mono.downloads.cancel(listOf(track.id)) }
                }
                null -> Unit
            }
            if (track.playable && download?.state == DownloadState.COMPLETED) MenuItem(Icons.Rounded.FileDownload, stringResource(R.string.common_export_to_folder)) {
                act { mono.container.exporter.request(listOf(track.id), false) }
            }
            if (party?.isHost != false) {
                MenuItem(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.track_menu_play_next)) {
                    act { mono.player.playNext(track); mono.toast(mono.str(R.string.track_menu_playing_next)) }
                }
                MenuItem(Icons.AutoMirrored.Rounded.PlaylistAdd, stringResource(R.string.common_add_to_queue)) {
                    act { mono.player.addToQueue(track); mono.toast(mono.str(R.string.track_menu_added_to_queue)) }
                }
            }
            if (party != null && track.playable) MenuItem(Icons.Rounded.Group, stringResource(R.string.party_request)) {
                act { mono.toast(mono.str(if (mono.container.party.request(track)) R.string.party_requested else R.string.party_reconnecting)) }
            }
            if (party?.isHost != false && track.playable && !track.isUnreleased) MenuItem(Icons.Rounded.Radio, stringResource(R.string.action_start_radio)) { act { mono.startRadio(listOf(track), track.title, "track") } }
            if (track.playable && !track.isUnreleased) MenuItem(Icons.Rounded.AutoAwesomeMotion, stringResource(R.string.track_menu_start_mix)) { act { mono.openMix(RadioApi.trackMix(track.id)) } }
            if (track.albumId != null) MenuItem(Icons.Rounded.Album, stringResource(R.string.track_menu_go_to_album)) { act { mono.openAlbumOf(track) } }
            val artists = track.linkedArtists
            artists.forEach { artist ->
                MenuItem(Icons.Rounded.Person, artistAction(stringResource(R.string.track_menu_go_to_artist), artist, artists)) { act { mono.openArtist(artist.id) } }
            }
            MenuItem(Icons.Rounded.Share, stringResource(R.string.action_share)) {
                act {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_TEXT, "${track.title} — ${track.artistLine}\nhttps://monochrome.st/track/${android.net.Uri.encode(track.id)}")
                    }
                    context.startActivity(android.content.Intent.createChooser(send, null))
                }
            }
            SourceRow(track, onDismiss)
            CoverRows(CoverTarget(CoverKind.TRACK, track.id, track.artwork), onDismiss)
            TrackMenuExtras(track, onDismiss)
        }
    }
}

@Composable
private fun MenuItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Mono.Muted, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
