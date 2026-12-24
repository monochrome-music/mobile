package st.monochrome.app.ui.account

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import st.monochrome.app.ui.components.GlassPage
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PersonOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import st.monochrome.app.data.Profiles
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.DetailScaffold
import st.monochrome.app.ui.components.LoadingState
import st.monochrome.app.ui.components.MediaCard
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.PillButton
import st.monochrome.app.ui.components.SectionHeader
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.darken
import st.monochrome.app.ui.theme.rememberAccent
import st.monochrome.core.LastfmItem
import st.monochrome.core.LastfmKind
import st.monochrome.core.LastfmStats
import st.monochrome.core.LastfmTarget
import st.monochrome.core.ProfileStatus
import st.monochrome.core.PublicProfile
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import st.monochrome.app.R
import java.text.NumberFormat

private sealed interface ProfileLoad {
    data object Loading : ProfileLoad
    data object Failed : ProfileLoad
    data class Ready(val page: PublicProfile?) : ProfileLoad
}

@Composable
fun ProfileScreen(username: String, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val own by mono.container.account.profile.collectAsStateWithLifecycle()
    var state by remember { mutableStateOf<ProfileLoad>(ProfileLoad.Loading) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(username, attempt, own) {
        if (state !is ProfileLoad.Ready) state = ProfileLoad.Loading
        state = runCatching { mono.container.profiles.load(username) }.fold({ ProfileLoad.Ready(it) }, { ProfileLoad.Failed })
    }

    when (val s = state) {
        is ProfileLoad.Ready -> s.page?.let { ProfileContent(it, contentPadding) } ?: Placeholder {
            MessageState(stringResource(R.string.profile_not_found_title), stringResource(R.string.profile_not_found_body, username), Icons.Rounded.PersonOff, stringResource(R.string.profile_go_back), mono.back)
        }
        ProfileLoad.Loading -> Placeholder { LoadingState() }
        ProfileLoad.Failed -> Placeholder {
            MessageState(stringResource(R.string.profile_load_failed), stringResource(R.string.error_check_connection), action = stringResource(R.string.action_retry), onAction = { attempt++ })
        }
    }
}

@Composable
private fun Placeholder(content: @Composable () -> Unit) = GlassPage {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun ProfileContent(page: PublicProfile, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val p = page.profile
    val name = p.displayName?.ifBlank { null } ?: p.username ?: stringResource(R.string.profile_fallback_name)
    val lastfm = if (page.showLastfm) p.lastfmUsername?.ifBlank { null } else null
    val accent by rememberAccent(p.banner ?: p.avatarUrl)
    val listState = rememberLazyListState()
    var editing by remember { mutableStateOf(false) }
    var stats by remember(lastfm) { mutableStateOf<LastfmStats?>(null) }

    LaunchedEffect(lastfm) { lastfm?.let { stats = mono.container.profiles.lastfmStats(it) } }

    fun open(url: String) = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }

    fun select(kind: LastfmKind, title: String, artist: String?) {
        scope.launch {
            when (val t = runCatching { mono.container.profiles.lastfmTarget(kind, title, artist) }.getOrNull()) {
                is LastfmTarget.Track -> mono.player.play(listOf(t.track), from = t.track.title)
                is LastfmTarget.Album -> mono.openAlbum(t.id)
                is LastfmTarget.Artist -> mono.openArtist(t.id)
                else -> mono.toast(mono.str(R.string.profile_toast_not_available))
            }
        }
    }

    DetailScaffold(name, listState, threshold = 400) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
            item {
                Box(Modifier.fillMaxWidth().height(200.dp).clipToBounds().background(Brush.verticalGradient(listOf(accent.darken(0.3f), Mono.Black)))) {
                    p.banner?.ifBlank { null }?.let { banner ->
                        Artwork(banner, Modifier.fillMaxSize(), radius = 0.dp)
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.25f), 0.5f to Color.Transparent, 1f to Mono.Black.copy(alpha = 0.6f))))
                    }
                }
                Artwork(
                    p.avatarUrl,
                    Modifier.padding(start = 20.dp).offset(y = (-52).dp).size(104.dp).border(4.dp, Mono.Black, CircleShape),
                    circle = true,
                )
                Column(Modifier.offset(y = (-40).dp).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column {
                        Text(name, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        p.username?.let { Text(stringResource(R.string.profile_handle, it), style = MaterialTheme.typography.bodyLarge, color = Mono.Muted) }
                    }
                    if (page.isOwner) PillButton(stringResource(R.string.account_edit_profile), icon = Icons.Rounded.Edit) { editing = true }
                    Profiles.status(p.status)?.let { s ->
                        StatusCard(s) {
                            val id = s.id
                            if (s.kind == "album" && id != null) mono.openAlbum(id) else select(LastfmKind.TRACK, s.title, s.subtitle)
                        }
                    }
                    p.about?.ifBlank { null }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    val site = p.website?.ifBlank { null }?.let { if ("://" in it) it else "https://$it" }
                    if (site != null || lastfm != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            site?.let { url -> LinkLabel(Uri.parse(url).host ?: url) { open(url) } }
                            lastfm?.let { u -> LinkLabel("Last.fm") { open("https://last.fm/user/" + Uri.encode(u)) } }
                        }
                    }
                }
            }
            if (p.favoriteAlbums.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.profile_favorite_albums), Modifier.offset(y = (-40).dp)) }
                item {
                    LazyRow(Modifier.offset(y = (-40).dp), contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(p.favoriteAlbums, key = { it.id }) { a ->
                            Column(Modifier.width(150.dp)) {
                                MediaCard(a.title, a.artist, a.cover, { mono.openAlbum(a.id) })
                                if (a.description.isNotBlank()) Text(a.description, style = MaterialTheme.typography.bodySmall, color = Mono.Faint, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            if (page.showPlaylists) {
                item { SectionHeader(stringResource(R.string.profile_editor_public_playlists), Modifier.offset(y = (-40).dp)) }
                item {
                    if (page.playlists.isEmpty()) {
                        Text(stringResource(R.string.profile_no_public_playlists), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, modifier = Modifier.offset(y = (-40).dp).padding(horizontal = 20.dp))
                    } else {
                        LazyRow(Modifier.offset(y = (-40).dp), contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(page.playlists, key = { it.id }) { pl ->
                                MediaCard(pl.name, pluralStringResource(R.plurals.profile_playlist_tracks, pl.trackCount, pl.trackCount), pl.cover, { mono.openPlaylist(pl.id) })
                            }
                        }
                    }
                }
            }
            if (lastfm != null) lastfmSections(stats, ::select)
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (editing) {
        val user by mono.container.account.user.collectAsStateWithLifecycle()
        val own by mono.container.account.profile.collectAsStateWithLifecycle()
        ProfileEditorDialog(own, user?.name, onDismiss = { editing = false })
    }
}

@Composable
private fun StatusCard(status: ProfileStatus, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Mono.Raised).clickable(onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(status.image, Modifier.size(44.dp), radius = 4.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.profile_listening_to), style = MaterialTheme.typography.labelSmall, color = Mono.Faint)
            Text(status.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            status.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Mono.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (status.kind != "album") Icon(Icons.Rounded.PlayArrow, stringResource(R.string.action_play), tint = Mono.Muted)
    }
}

@Composable
private fun LinkLabel(title: String, onClick: () -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Link, null, tint = Mono.Muted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(title, style = MaterialTheme.typography.labelLarge, color = Mono.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun plays(item: LastfmItem): String? = item.plays?.let {
    pluralStringResource(R.plurals.profile_lastfm_plays, it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), NumberFormat.getIntegerInstance().format(it))
}

private fun LazyListScope.lastfmSections(stats: LastfmStats?, select: (LastfmKind, String, String?) -> Unit) {
    val mod = Modifier.offset(y = (-40).dp)
    if (stats == null) {
        item { SectionHeader("Last.fm", mod) }
        item { LoadingState(mod.height(120.dp)) }
        return
    }
    if (stats.recent.isEmpty() && stats.topArtists.isEmpty() && stats.topAlbums.isEmpty() && stats.topTracks.isEmpty()) {
        item { SectionHeader("Last.fm", mod) }
        item { Text(stringResource(R.string.profile_lastfm_empty), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, modifier = mod.padding(horizontal = 20.dp)) }
        return
    }
    if (stats.recent.isNotEmpty()) {
        item { SectionHeader(stringResource(R.string.profile_recent_scrobbles), mod) }
        items(stats.recent) { item ->
            val detail = if (item.nowPlaying) stringResource(R.string.profile_scrobbling_now) else item.playedAt?.let {
                DateUtils.getRelativeTimeSpanString(it * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
            }
            LastfmRow(item, detail, mod) { select(LastfmKind.TRACK, item.name, item.artist) }
        }
    }
    if (stats.topArtists.isNotEmpty()) {
        item { SectionHeader(stringResource(R.string.profile_top_artists), mod) }
        item {
            LazyRow(mod, contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(stats.topArtists) { a -> MediaCard(a.name, plays(a), a.image, { select(LastfmKind.ARTIST, a.name, null) }, width = 120.dp, circle = true) }
            }
        }
    }
    if (stats.topAlbums.isNotEmpty()) {
        item { SectionHeader(stringResource(R.string.profile_top_albums), mod) }
        item {
            LazyRow(mod, contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(stats.topAlbums) { a ->
                    MediaCard(a.name, listOfNotNull(a.artist, plays(a)).joinToString(" · "), a.image, { select(LastfmKind.ALBUM, a.name, a.artist) }, width = 140.dp)
                }
            }
        }
    }
    if (stats.topTracks.isNotEmpty()) {
        item { SectionHeader(stringResource(R.string.profile_top_tracks), mod) }
        items(stats.topTracks) { t -> LastfmRow(t, plays(t), mod) { select(LastfmKind.TRACK, t.name, t.artist) } }
    }
}

@Composable
private fun LastfmRow(item: LastfmItem, detail: String?, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(item.image, Modifier.size(48.dp), radius = 4.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            item.artist?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Mono.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        detail?.let {
            Spacer(Modifier.width(8.dp))
            Text(it, style = MaterialTheme.typography.labelSmall, color = if (item.nowPlaying) Mono.Text else Mono.Faint, maxLines = 1)
        }
    }
}
