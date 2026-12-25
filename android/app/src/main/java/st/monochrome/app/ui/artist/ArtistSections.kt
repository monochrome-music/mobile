package st.monochrome.app.ui.artist

import st.monochrome.app.ui.components.Quiet
import st.monochrome.app.ui.components.GlassItem
import st.monochrome.app.ui.components.GlassSheet
import st.monochrome.app.ui.components.GlassMenu
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import kotlinx.coroutines.launch
import st.monochrome.app.R
import st.monochrome.app.data.Album
import st.monochrome.app.data.Artist
import st.monochrome.app.data.ArtistExtras
import st.monochrome.app.data.ArtistPage
import st.monochrome.app.data.ArtistRef
import st.monochrome.app.data.Discography
import st.monochrome.app.data.LibraryState
import st.monochrome.app.data.SocialLink
import st.monochrome.app.data.Track
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.MonoActions
import st.monochrome.app.ui.components.AlbumCard
import st.monochrome.app.ui.components.ArtistRow
import st.monochrome.app.ui.components.Leading
import st.monochrome.app.ui.components.PillButton
import st.monochrome.app.ui.components.SectionHeader
import st.monochrome.app.ui.components.TrackRow
import st.monochrome.app.ui.theme.Mono

@Composable
internal fun rememberArtistExtras(artist: Artist): ArtistExtras? {
    val pages = LocalMono.current.container.pages
    var extras by remember(artist.id) { mutableStateOf<ArtistExtras?>(null) }
    LaunchedEffect(artist.id) { extras = runCatching { pages.artistExtras(artist.id, artist.name) }.getOrNull() }
    return extras
}

@Composable
internal fun rememberSimilarArtists(artist: Artist): List<Artist> {
    val pages = LocalMono.current.container.pages
    var list by remember(artist.id) { mutableStateOf(emptyList<Artist>()) }
    LaunchedEffect(artist.id) { list = runCatching { pages.similarArtists(ArtistRef(artist.id, artist.name)) }.getOrDefault(emptyList()) }
    return list
}

internal class PopularState(
    val tracks: List<Track>,
    val count: Int,
    val hasMore: Boolean,
    val loading: Boolean,
    val more: () -> Unit,
    val less: () -> Unit,
)

@Composable
internal fun rememberPopular(page: ArtistPage): PopularState {
    val pages = LocalMono.current.container.pages
    val scope = rememberCoroutineScope()
    var tracks by remember(page.artist.id) { mutableStateOf(page.topTracks) }
    var count by rememberSaveable(page.artist.id) { mutableStateOf(5) }
    var hasMore by remember(page.artist.id) { mutableStateOf(true) }
    var loading by remember(page.artist.id) { mutableStateOf(false) }
    return PopularState(tracks, count, hasMore, loading, more = {
        val target = if (count < 10) 10 else count + 10
        if (tracks.size >= target || !hasMore) {
            count = minOf(target, tracks.size)
            if (tracks.size <= count) hasMore = false
        } else if (!loading) {
            loading = true
            scope.launch {
                val r = runCatching { pages.artistTracks(page.artist.id, page.artist.name, target) }.getOrNull()
                loading = false
                if (r != null) {
                    if (r.tracks.size >= tracks.size) tracks = r.tracks
                    hasMore = r.hasMore
                    count = minOf(target, tracks.size)
                }
            }
        }
    }, less = { count = 5 })
}

internal fun LazyListScope.artistAbout(extras: ArtistExtras?, onReadMore: () -> Unit) {
    if (extras == null) return
    extras.popularity?.let { p ->
        item(key = "popularity") {
            Text(stringResource(R.string.artist_popularity, NumberFormat.getPercentInstance().format(p / 100.0)), style = MaterialTheme.typography.labelMedium, color = Mono.Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp))
        }
    }
    extras.bio?.let { bio ->
        item(key = "bio") {
            val long = bio.length > 200
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp)) {
                Text(
                    if (long) bio.take(200).trim() + "..." else bio,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Mono.Muted,
                )
                if (long) Text(
                    stringResource(R.string.artist_read_more),
                    style = MaterialTheme.typography.labelLarge,
                    color = Mono.Text,
                    modifier = Modifier.padding(top = 6.dp).clip(CircleShape).clickable(onClick = onReadMore).padding(vertical = 4.dp),
                )
            }
        }
    }
    if (extras.links.isNotEmpty()) item(key = "links") { LinksRow(extras.links) }
}

@Composable
private fun LinksRow(links: List<SocialLink>) {
    val uri = LocalUriHandler.current
    val groups = links.groupBy { it.service }.values.toList()
    val primary = groups.filter { it.first().primary }
    val rest = groups.filter { !it.first().primary }
    fun open(url: String) = runCatching { uri.openUri(url) }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 14.dp),
    ) {
        items(primary, key = { it.first().service }) { g ->
            var expanded by remember { mutableStateOf(false) }
            Quiet {
                Box {
                    LinkChip(g.first().label, g.size) { if (g.size == 1) open(g.first().url) else expanded = true }
                    GlassMenu(expanded, onDismissRequest = { expanded = false }) {
                        g.forEach { l -> GlassItem(text = { Text(l.text) }, onClick = { expanded = false; open(l.url) }) }
                    }
                }
            }
        }
        if (rest.isNotEmpty()) item(key = "more") {
            var expanded by remember { mutableStateOf(false) }
            Quiet {
                Box {
                    Box(
                        Modifier.height(34.dp).width(40.dp).clip(CircleShape).background(Mono.Elevated).clickable { expanded = true },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.MoreHoriz, stringResource(R.string.artist_more_links), tint = Mono.Text) }
                    GlassMenu(expanded, onDismissRequest = { expanded = false }) {
                        rest.flatten().forEach { l ->
                            GlassItem(
                                text = { Text(if (l.service == "web") l.text else l.label) },
                                onClick = { expanded = false; open(l.url) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkChip(label: String, count: Int, onClick: () -> Unit) {
    Row(
        Modifier.height(34.dp).clip(CircleShape).background(Mono.Elevated).clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Link, null, tint = Mono.Text, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        if (count > 1) {
            Spacer(Modifier.width(6.dp))
            Text("$count", style = MaterialTheme.typography.labelSmall, color = Mono.Muted)
        }
    }
}

internal fun LazyListScope.popularTracks(state: PopularState, from: String, mono: MonoActions) {
    if (state.tracks.isEmpty()) return
    item(key = "popularHeader") { SectionHeader(stringResource(R.string.artist_popular)) }
    itemsIndexed(state.tracks.take(state.count), key = { _, t -> "top" + t.id }) { i, t ->
        TrackRow(t, onClick = { mono.player.play(state.tracks, i, from = from) }, leading = Leading.Index, index = i)
    }
    item(key = "popularMore") {
        Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.tracks.size > state.count || state.hasMore) {
                TextButton(onClick = state.more, enabled = !state.loading) {
                    Text(stringResource(if (state.count < 10) R.string.artist_show_more else R.string.artist_load_more), color = Mono.Muted, style = MaterialTheme.typography.labelLarge)
                }
            }
            if (state.count > 5) {
                TextButton(onClick = state.less) { Text(stringResource(R.string.artist_show_less), color = Mono.Muted, style = MaterialTheme.typography.labelLarge) }
            }
            if (state.loading) CircularProgressIndicator(color = Mono.Muted, strokeWidth = 2.dp, modifier = Modifier.padding(start = 8.dp).size(16.dp))
        }
    }
}

internal fun LazyListScope.inLibrary(artist: Artist, lib: LibraryState, open: Boolean, onToggle: () -> Unit, mono: MonoActions) {
    fun matches(refs: List<ArtistRef>) = refs.any { it.id == artist.id || it.name.equals(artist.name, ignoreCase = true) }
    val albums = lib.albums.map { it.album }.filter { matches(it.artists) }
    val tracks = lib.liked.map { it.track }.filter { matches(it.artists) }.sortedBy { it.title.lowercase() }
    if (albums.isEmpty() && tracks.isEmpty()) return
    item(key = "libHeader") {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.artist_in_your_library), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.width(8.dp))
            Text("${albums.size + tracks.size}", style = MaterialTheme.typography.labelLarge, color = Mono.Muted, modifier = Modifier.weight(1f))
            Icon(
                Icons.Rounded.ExpandMore,
                stringResource(if (open) R.string.artist_collapse else R.string.artist_expand),
                tint = Mono.Muted,
                modifier = Modifier.rotate(if (open) 180f else 0f),
            )
        }
    }
    if (!open) return
    if (albums.isNotEmpty()) item(key = "libAlbums") {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(bottom = 8.dp),
        ) {
            items(albums, key = { it.id }) { a -> AlbumCard(a, { mono.open(a) }, width = 130.dp, showArtist = false) }
        }
    }
    itemsIndexed(tracks, key = { _, t -> "lib" + t.id }) { i, t ->
        TrackRow(t, onClick = { mono.player.play(tracks, i, from = artist.name) })
    }
}

internal fun LazyListScope.similarArtists(list: List<Artist>, mono: MonoActions) {
    if (list.isEmpty()) return
    item(key = "similarHeader") { SectionHeader(stringResource(R.string.common_similar_artists)) }
    item(key = "similar") { ArtistRow(list, { mono.open(it) }) }
}

internal fun LazyListScope.discographyButton(onClick: () -> Unit) {
    item(key = "discography") {
        PillButton(stringResource(R.string.artist_download_discography), Modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp), icon = Icons.Rounded.Download, onClick = onClick)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BioSheet(name: String, bio: String, source: String?, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    GlassSheet(onDismissRequest = onDismiss, sheetState = sheet, handle = true) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text(stringResource(R.string.artist_biography), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(16.dp))
            Text(name, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(12.dp))
            Text(bio, style = MaterialTheme.typography.bodyLarge)
            if (source != null) {
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.artist_bio_source, source), style = MaterialTheme.typography.bodySmall, color = Mono.Faint)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiscographySheet(artist: Artist, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var disco by remember { mutableStateOf<Discography?>(null) }
    var failed by remember { mutableStateOf(false) }
    var albums by remember { mutableStateOf(true) }
    var eps by remember { mutableStateOf(true) }
    var singles by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }

    LaunchedEffect(artist.id) {
        runCatching { mono.container.pages.discography(artist.id) }.onSuccess { disco = it }.onFailure { failed = true }
    }

    GlassSheet(onDismissRequest = onDismiss, sheetState = sheet, handle = true) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
            Text(stringResource(R.string.artist_discography_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.artist_discography_body, artist.name), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
            Spacer(Modifier.height(12.dp))
            val d = disco
            when {
                d != null -> {
                    CheckRow(stringResource(R.string.artist_discography_albums), d.albums.size, albums) { albums = it }
                    CheckRow(stringResource(R.string.artist_discography_eps), d.eps.size, eps) { eps = it }
                    CheckRow(stringResource(R.string.artist_discography_singles), d.singles.size, singles) { singles = it }
                }
                failed -> Text(stringResource(R.string.artist_discography_failed), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 24.dp))
                else -> Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Mono.Muted, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillButton(stringResource(R.string.action_cancel), onClick = onDismiss)
                Spacer(Modifier.weight(1f))
                if (working) CircularProgressIndicator(color = Mono.Text, strokeWidth = 2.dp, modifier = Modifier.padding(end = 12.dp).size(20.dp))
                PillButton(stringResource(R.string.action_download), filled = true, icon = Icons.Rounded.Download) {
                    val ready = disco ?: return@PillButton
                    if (working) return@PillButton
                    if (!albums && !eps && !singles) {
                        mono.toast(mono.str(R.string.artist_discography_select_one))
                        return@PillButton
                    }
                    val picked: List<Album> = (if (albums) ready.albums else emptyList()) +
                        (if (eps) ready.eps else emptyList()) + (if (singles) ready.singles else emptyList())
                    if (picked.isEmpty()) {
                        onDismiss()
                        return@PillButton
                    }
                    working = true
                    scope.launch {
                        val tracks = runCatching { mono.container.pages.releaseTracks(picked) }.getOrDefault(emptyList())
                        working = false
                        if (tracks.isEmpty()) mono.toast(mono.str(R.string.artist_discography_nothing)) else mono.download(tracks)
                        onDismiss()
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckRow(title: String, count: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = checked,
            onCheckedChange = onChange,
            colors = CheckboxDefaults.colors(checkedColor = Mono.Text, uncheckedColor = Mono.Muted, checkmarkColor = Mono.Black),
        )
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.width(8.dp))
        Text("$count", style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
