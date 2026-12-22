package st.monochrome.app.ui.album

import st.monochrome.app.data.cover
import st.monochrome.app.ui.theme.monoShadow
import st.monochrome.app.ui.theme.MonoStyle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import java.text.NumberFormat
import java.time.format.FormatStyle
import st.monochrome.app.R
import st.monochrome.app.data.HomePrefs
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import st.monochrome.app.data.AlbumPage
import st.monochrome.app.data.CatalogApi
import st.monochrome.app.data.albumIds
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.offlineAlbum
import st.monochrome.app.data.totalDurationMs
import st.monochrome.app.data.year
import st.monochrome.app.i18n.UiText
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.DetailScaffold
import st.monochrome.app.ui.components.DownloadButton
import st.monochrome.app.ui.components.EntityMenuButton
import st.monochrome.app.ui.components.EntityTarget
import st.monochrome.app.ui.components.Leading
import st.monochrome.app.ui.components.Loadable
import st.monochrome.app.ui.components.LoadingState
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.TrackRow
import st.monochrome.app.ui.components.typeName
import st.monochrome.app.ui.mix.RadioMixButtons
import st.monochrome.app.ui.components.formatLongDuration
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.contrasting
import st.monochrome.app.ui.theme.rememberAccent

class AlbumViewModel(private val api: CatalogApi, private val id: String, private val offline: () -> AlbumPage?) : ViewModel() {
    private val _state = MutableStateFlow<Loadable<AlbumPage>>(Loadable.Loading)
    val state = _state.asStateFlow()

    init { load() }

    fun load() {
        _state.value = Loadable.Loading
        viewModelScope.launch {
            _state.value = runCatching { Loadable.Ready(api.album(id)) }
                .getOrElse { offline()?.let { Loadable.Ready(it) } ?: Loadable.Failed(UiText.Res(R.string.album_load_failed)) }
        }
    }
}

@Composable
fun AlbumScreen(id: String, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val vm: AlbumViewModel = viewModel(key = "album-$id") { AlbumViewModel(mono.container.catalog, id) { mono.downloads.state.value.offlineAlbum(id) } }
    val state by vm.state.collectAsStateWithLifecycle()
    when (val s = state) {
        Loadable.Loading -> LoadingState()
        is Loadable.Failed -> Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.Center) {
            MessageState(s.message, stringResource(R.string.error_check_connection), action = stringResource(R.string.action_retry), onAction = vm::load)
        }
        is Loadable.Ready -> AlbumContent(s.value, contentPadding)
    }
}

@Composable
private fun AlbumContent(page: AlbumPage, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val untitled = stringResource(R.string.album_untitled_offline)
    val album = page.album.let { if (it.title.isBlank()) it.copy(title = untitled) else it }
    val accent by rememberAccent(album.cover)
    val lib by mono.library.state.collectAsStateWithLifecycle()
    val player by mono.player.state.collectAsStateWithLifecycle()
    val saved = album.id in lib.albumIds
    val listState = rememberLazyListState()
    val playingHere = player.current?.albumId == album.id && page.tracks.any { it.id == player.current?.id }
    val multiDisc = page.tracks.mapNotNull { it.discNumber }.distinct().size > 1
    val more = rememberAlbumMore(album)

    LaunchedEffect(album.id) {
        mono.library.recordRecent("album", album.id, album.title, album.artistLine, album.artwork)
    }

    CompositionLocalProvider(LocalAccent provides accent) {
        DetailScaffold(album.title, listState, accent, threshold = 700) {
            EntityMenuButton(EntityTarget.OfAlbum(album))
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
                item {
                    Box(Modifier.fillMaxWidth()) {
                        if (MonoStyle.blur && Build.VERSION.SDK_INT >= 31) AsyncImage(
                            model = album.cover,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize().blur(60.dp),
                        )
                        Box(
                            Modifier.matchParentSize().background(
                                Brush.verticalGradient(listOf(accent.copy(alpha = 0.55f), Mono.Black.copy(alpha = 0.7f), Mono.Black)),
                            ),
                        )
                        Column(
                            Modifier.fillMaxWidth().statusBarsPadding().padding(top = 64.dp, start = 24.dp, end = 24.dp, bottom = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Artwork(
                                album.cover,
                                Modifier.fillMaxWidth(0.68f).aspectRatio(1f).monoShadow(24.dp, MonoStyle.artShape(8.dp), accent),
                                radius = 8.dp,
                            )
                            Spacer(Modifier.height(24.dp))
                            Text(album.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.Center) {
                                album.artists.forEachIndexed { i, a ->
                                    Text(
                                        a.name + if (i < album.artists.lastIndex) stringResource(R.string.common_list_separator) else "",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = accent,
                                        modifier = Modifier.clickable(enabled = a.id.isNotEmpty()) { mono.openArtist(a.id) },
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                listOfNotNull(
                                    album.typeName(),
                                    album.year,
                                    pluralStringResource(R.plurals.common_song_count, page.tracks.size, page.tracks.size),
                                    formatLongDuration(page.totalDurationMs).takeIf { page.totalDurationMs > 0 },
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Mono.Muted,
                            )
                        }
                    }
                }
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = {
                            mono.library.toggleAlbum(album)
                            val likedCount = if (!saved && mono.container.homePrefs.flow(HomePrefs.LIKE_ALBUM_TRACKS).value) {
                                mono.library.likeAll(page.tracks)
                            } else 0
                            mono.toast(
                                when {
                                    saved -> mono.str(R.string.toast_removed_from_library)
                                    likedCount > 0 -> mono.plural(R.plurals.album_saved_and_liked, likedCount, likedCount)
                                    else -> mono.str(R.string.toast_saved_to_library)
                                }
                            )
                        }) {
                            Icon(
                                if (saved) Icons.Rounded.CheckCircle else Icons.Rounded.AddCircleOutline,
                                stringResource(if (saved) R.string.action_remove_from_library else R.string.action_save_to_library),
                                tint = if (saved) accent else Mono.Muted,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        DownloadButton(page.tracks, page.album.title)
                        RadioMixButtons("album", album.title, id = album.id, mixArtist = album.artists.firstOrNull { it.id.isNotEmpty() }?.id)
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { mono.player.play(page.tracks, shuffle = true, from = page.album.title) }) {
                            Icon(Icons.Rounded.Shuffle, stringResource(R.string.action_shuffle), tint = Mono.Muted, modifier = Modifier.size(26.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier.size(56.dp).clip(CircleShape).background(accent).clickable {
                                if (playingHere) mono.player.toggle() else mono.player.play(page.tracks, from = page.album.title)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (playingHere && player.playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                stringResource(R.string.action_play),
                                tint = accent.contrasting(),
                                modifier = Modifier.size(30.dp),
                            )
                        }
                    }
                }
                itemsIndexed(page.tracks, key = { _, t -> t.id }) { i, t ->
                    if (multiDisc && (i == 0 || page.tracks[i - 1].discNumber != t.discNumber)) {
                        Text(
                            stringResource(R.string.album_disc_number, NumberFormat.getIntegerInstance().format((t.discNumber ?: 0).toLong())),
                            style = MaterialTheme.typography.labelMedium,
                            color = Mono.Muted,
                            modifier = Modifier.padding(start = 20.dp, top = if (i == 0) 4.dp else 20.dp, bottom = 6.dp),
                        )
                    }
                    val sameArtist = t.artistLine == album.artistLine
                    TrackRow(
                        t,
                        onClick = { mono.player.play(page.tracks, i, from = page.album.title) },
                        leading = Leading.Number,
                        index = i,
                        showArtist = !sameArtist,
                        showDuration = sameArtist,
                    )
                }
                item {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 24.dp)) {
                        album.releaseDate?.let { d ->
                            val locale = LocalConfiguration.current.locales[0]
                            val pretty = runCatching {
                                LocalDate.parse(d.take(10)).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale))
                            }.getOrNull()
                            if (pretty != null) Text(pretty, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                        }
                        more.originalYear?.let {
                            Text(stringResource(R.string.album_originally_released, it), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                        }
                        page.copyright?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall, color = Mono.Faint)
                        }
                    }
                }
                albumMoreSections(album, more, mono)
                item(key = "end") { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}
