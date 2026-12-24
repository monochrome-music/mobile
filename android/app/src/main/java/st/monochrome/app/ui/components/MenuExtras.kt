package st.monochrome.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import st.monochrome.app.R
import st.monochrome.app.data.Album
import st.monochrome.app.data.AlbumPage
import st.monochrome.app.data.Artist
import st.monochrome.app.data.ArtistRef
import st.monochrome.app.data.CoverArt
import st.monochrome.app.data.CoverTarget
import st.monochrome.app.data.Menu
import st.monochrome.app.data.PodcastShow
import st.monochrome.app.data.Track
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.cover
import st.monochrome.app.data.label
import st.monochrome.app.data.labelRes
import st.monochrome.app.ui.CoverRows
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.CoverKind
import st.monochrome.core.PinnedItem

@Composable
fun MenuRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Mono.Muted, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

fun copyLink(context: Context, url: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Monochrome", url))
}

fun shareLink(context: Context, url: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
    }
    context.startActivity(Intent.createChooser(send, null))
}

@Composable
fun TrackMenuExtras(track: Track, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val menu = mono.container.menu
    val context = LocalContext.current
    val blocked by menu.blocked.collectAsStateWithLifecycle()
    val playlists by mono.playlists.state.collectAsStateWithLifecycle()
    val slot = remember { menu.slot }
    var info by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { menu.slot = null } }

    MenuRow(Icons.Rounded.Link, stringResource(R.string.menu_copy_link)) {
        copyLink(context, Menu.link("track", track.id))
        mono.toast(mono.str(R.string.menu_link_copied))
        onDismiss()
    }
    MenuRow(Icons.Rounded.Info, stringResource(R.string.menu_track_info)) { info = true }
    if (slot != null && playlists.playlists.firstOrNull { it.id == slot.id }?.tracks?.any { it.track.id == track.id } == true) {
        MenuRow(Icons.Rounded.RemoveCircleOutline, stringResource(R.string.menu_remove_from_playlist)) {
            mono.playlists.removeTrack(slot.id, track.id, slot.index)
            mono.toast(mono.str(R.string.menu_removed_from_playlist))
            onDismiss()
        }
    }
    MenuRow(Icons.Rounded.Block, stringResource(if (track.id in blocked.trackIds) R.string.menu_unblock_track else R.string.menu_block_track)) {
        mono.toast(mono.text(menu.toggleBlock(track)))
        onDismiss()
    }
    track.albumId?.let { albumId ->
        MenuRow(Icons.Rounded.Block, stringResource(if (albumId in blocked.albumIds) R.string.menu_unblock_album else R.string.menu_block_album)) {
            mono.toast(mono.text(menu.toggleBlock(albumOf(track, albumId, mono.str(R.string.menu_unknown_album)))))
            onDismiss()
        }
    }
    track.artists.firstOrNull { it.id.isNotEmpty() }?.let { artist ->
        MenuRow(Icons.Rounded.Block, stringResource(if (artist.id in blocked.artistIds) R.string.menu_unblock_artist else R.string.menu_block_artist)) {
            mono.toast(mono.text(menu.toggleBlock(artist)))
            onDismiss()
        }
    }
    if (info) TrackInfoSheet(track) { info = false }
}

private fun albumOf(track: Track, id: String, unknown: String): Album = Album(
    id = id,
    title = track.albumTitle ?: unknown,
    artists = track.artists,
    artwork = track.artwork,
    releaseDate = null,
    releaseType = null,
    explicit = false,
    label = null,
    trackCount = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackInfoSheet(track: Track, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val page by produceState<AlbumPage?>(null, track.albumId) {
        value = track.albumId?.let { runCatching { mono.container.catalog.album(it) }.getOrNull() }
    }
    val album = page?.album
    val full = page?.tracks?.firstOrNull { it.id == track.id } ?: track
    val quality = mono.container.resolver.info(track.id)?.label ?: stringResource(mono.container.streaming.now.labelRes)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Mono.Raised,
    ) {
        SelectionContainer {
            Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                Text(track.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                val unknown = stringResource(R.string.track_info_unknown)
                InfoRow(stringResource(R.string.track_info_title), track.title)
                InfoRow(stringResource(R.string.track_info_artist), track.artistLine)
                InfoRow(stringResource(R.string.track_info_album), track.albumTitle ?: album?.title ?: unknown)
                album?.takeIf { it.artists.isNotEmpty() }?.let { InfoRow(stringResource(R.string.track_info_album_artist), it.artistLine) }
                full.trackNumber?.let { InfoRow(stringResource(R.string.track_info_track_number), NumberFormat.getIntegerInstance().format(it.toLong())) }
                full.discNumber?.let { InfoRow(stringResource(R.string.track_info_disc_number), NumberFormat.getIntegerInstance().format(it.toLong())) }
                InfoRow(stringResource(R.string.track_info_duration), formatDuration(track.durationMs))
                InfoRow(stringResource(R.string.track_info_release_date), album?.releaseDate?.let(::prettyDate) ?: unknown)
                InfoRow(stringResource(R.string.track_info_explicit), stringResource(if (track.explicit) R.string.common_yes else R.string.common_no))
                InfoRow(stringResource(R.string.track_info_quality), quality)
                InfoRow(stringResource(R.string.track_info_track_id), track.id)
                track.albumId?.let { InfoRow(stringResource(R.string.track_info_album_id), it) }
            }
        }
    }
}

private fun prettyDate(raw: String): String =
    runCatching { LocalDate.parse(raw.take(10)).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)) }.getOrDefault(raw)

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, modifier = Modifier.width(120.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

sealed interface EntityTarget {
    val kind: String
    val id: String
    val name: String
    val cover: String?

    data class OfAlbum(val album: Album) : EntityTarget {
        override val kind get() = "album"
        override val id get() = album.id
        override val name get() = album.title
        override val cover get() = album.artwork
    }

    data class OfArtist(val artist: Artist) : EntityTarget {
        override val kind get() = "artist"
        override val id get() = artist.id
        override val name get() = artist.name
        override val cover get() = artist.avatar
    }
}

@Composable
fun BoxScope.EntityMenuButton(target: EntityTarget) {
    var open by remember { mutableStateOf(false) }
    MoreButton { open = true }
    if (open) EntityMenuSheet(target) { open = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoxScope.PodcastMenuButton(show: PodcastShow) {
    var open by remember { mutableStateOf(false) }
    MoreButton { open = true }
    if (open) ModalBottomSheet(
        onDismissRequest = { open = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Mono.Raised,
        dragHandle = null,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(CoverArt.of(show.image, album = show.id), Modifier.size(52.dp), radius = 4.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(show.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.podcast_kind), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
            }
            HorizontalDivider(color = Mono.Divider)
            Spacer(Modifier.height(6.dp))
            CoverRows(CoverTarget(CoverKind.ALBUM, show.id, show.image)) { open = false }
        }
    }
}

@Composable
private fun BoxScope.MoreButton(onClick: () -> Unit) {
    Box(Modifier.align(Alignment.TopEnd).zIndex(1f).statusBarsPadding().height(56.dp).padding(end = 4.dp), contentAlignment = Alignment.Center) {
        IconButton(onClick = onClick) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MoreHoriz, stringResource(R.string.menu_more_options), tint = Color.White)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntityMenuSheet(target: EntityTarget, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val menu = mono.container.menu
    val context = LocalContext.current
    val blocked by menu.blocked.collectAsStateWithLifecycle()
    val pins by menu.pins.collectAsStateWithLifecycle()
    val pinned = pins.any { it.kind == target.kind && it.id == target.id }
    val url = Menu.link(target.kind, target.id)
    val isBlocked = when (target) {
        is EntityTarget.OfAlbum -> target.id in blocked.albumIds
        is EntityTarget.OfArtist -> target.id in blocked.artistIds
    }
    fun act(block: () -> Unit) {
        block()
        onDismiss()
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Mono.Raised,
        dragHandle = null,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork((target as? EntityTarget.OfAlbum)?.album?.cover ?: target.cover, Modifier.size(52.dp), radius = 4.dp, circle = target.kind == "artist")
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(target.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(if (target.kind == "album") R.string.common_album else R.string.common_artist), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
            }
            HorizontalDivider(color = Mono.Divider)
            Spacer(Modifier.height(6.dp))
            MenuRow(Icons.Rounded.Share, stringResource(R.string.action_share)) { act { shareLink(context, url) } }
            MenuRow(Icons.Rounded.Link, stringResource(R.string.menu_copy_link)) {
                act {
                    copyLink(context, url)
                    mono.toast(mono.str(R.string.menu_link_copied))
                }
            }
            MenuRow(Icons.Rounded.PushPin, stringResource(if (pinned) R.string.menu_unpin else R.string.menu_pin)) {
                act {
                    val on = menu.togglePin(target.kind, target.id, target.name, target.cover)
                    mono.toast(mono.str(if (on) R.string.menu_pinned_to_library else R.string.menu_unpinned_from_library))
                }
            }
            if (target is EntityTarget.OfAlbum) CoverRows(CoverTarget(CoverKind.ALBUM, target.id, target.cover), onDismiss)
            MenuRow(
                Icons.Rounded.Block,
                stringResource(
                    when (target) {
                        is EntityTarget.OfAlbum -> if (isBlocked) R.string.menu_unblock_album else R.string.menu_block_album
                        is EntityTarget.OfArtist -> if (isBlocked) R.string.menu_unblock_artist else R.string.menu_block_artist
                    },
                ),
            ) {
                act {
                    mono.toast(
                        mono.text(
                            when (target) {
                                is EntityTarget.OfAlbum -> menu.toggleBlock(target.album)
                                is EntityTarget.OfArtist -> menu.toggleBlock(ArtistRef(target.artist.id, target.artist.name))
                            },
                        ),
                    )
                }
            }
        }
    }
}

@Composable
fun PinnedRow() {
    val mono = LocalMono.current
    val menu = mono.container.menu
    val pins by menu.pins.collectAsStateWithLifecycle()
    if (pins.isEmpty()) return
    Column(Modifier.padding(bottom = 8.dp)) {
        Text(stringResource(R.string.menu_pinned), style = MaterialTheme.typography.labelMedium, color = Mono.Muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp)) {
            items(pins, key = { it.kind + it.id }) { pin -> PinChip(pin) }
        }
    }
}

@Composable
private fun PinChip(pin: PinnedItem) {
    val mono = LocalMono.current
    Row(
        Modifier.padding(end = 10.dp).widthIn(max = 220.dp).clip(RoundedCornerShape(8.dp)).background(Mono.Raised)
            .combinedClickable(
                onClick = {
                    when (pin.kind) {
                        "album" -> mono.openAlbum(pin.id)
                        "artist" -> mono.openArtist(pin.id)
                        "playlist", "user-playlist" -> mono.openPlaylist(pin.id)
                    }
                },
                onLongClick = {
                    mono.container.menu.togglePin(pin.kind, pin.id, pin.name, pin.cover)
                    mono.toast(mono.str(R.string.menu_unpinned_from_library))
                },
            )
            .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(CoverArt.of(pin.cover, album = pin.id.takeIf { pin.kind == "album" }), Modifier.size(36.dp), radius = 4.dp, circle = pin.kind == "artist")
        Spacer(Modifier.width(10.dp))
        Text(pin.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
