package st.monochrome.app.ui.mix

import st.monochrome.app.ui.theme.monoShadow
import st.monochrome.app.ui.theme.MonoStyle
import st.monochrome.app.i18n.mixTitle
import st.monochrome.app.i18n.mixSubtitle
import androidx.compose.ui.platform.LocalResources
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesomeMotion
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import st.monochrome.app.data.ItemRef
import st.monochrome.app.data.MixPage
import st.monochrome.app.data.Radio as RadioApi
import st.monochrome.app.data.Track
import st.monochrome.app.data.isSaved
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.MonoActions
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.DetailScaffold
import st.monochrome.app.ui.components.DownloadButton
import st.monochrome.app.ui.components.Loadable
import st.monochrome.app.ui.components.LoadingState
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.TrackRow
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.rememberAccent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import st.monochrome.app.R

fun MonoActions.startRadio(seeds: List<Track>, title: String, type: String) {
    val playable = seeds.filter { it.playable }
    if (playable.isEmpty()) return toast(str(R.string.mix_toast_radio_no_tracks))
    val name = title.trim()
    player.startRadio(playable, if (name.isEmpty()) str(R.string.mix_radio) else str(R.string.mix_radio_named, name))
    toast(
        when (type) {
            "album" -> str(R.string.mix_toast_radio_album, title)
            "artist" -> str(R.string.mix_toast_radio_artist, title)
            "track" -> str(R.string.mix_toast_radio_track, title)
            "playlist" -> str(R.string.mix_toast_radio_playlist, title)
            else -> str(R.string.mix_toast_radio_started, title)
        },
    )
}

@Composable
fun RadioMixButtons(kind: String, title: String, id: String? = null, tracks: List<Track> = emptyList(), mixArtist: String? = null) {
    val mono = LocalMono.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    IconButton(onClick = {
        if (tracks.isNotEmpty() || id == null) mono.startRadio(tracks, title, kind)
        else if (!loading) {
            loading = true
            scope.launch {
                runCatching { mono.container.radio.seeds(kind, id) }
                    .onSuccess { mono.startRadio(it, title, kind) }
                    .onFailure { mono.toast(mono.str(R.string.mix_toast_radio_no_tracks)) }
                loading = false
            }
        }
    }) {
        Icon(Icons.Rounded.Radio, stringResource(R.string.action_start_radio), tint = Mono.Muted, modifier = Modifier.size(26.dp))
    }
    if (mixArtist != null) IconButton(onClick = { mono.openMix(RadioApi.artistMix(mixArtist)) }) {
        Icon(Icons.Rounded.AutoAwesomeMotion, stringResource(R.string.mix_start_mix), tint = Mono.Muted, modifier = Modifier.size(26.dp))
    }
}

@Composable
fun RadioLoadingLabel(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.mix_radio_loading),
        style = MaterialTheme.typography.labelSmall,
        color = Color.White.copy(alpha = 0.6f),
        modifier = modifier,
    )
}

class MixViewModel(private val radio: RadioApi, private val id: String, private val saved: ItemRef?) : ViewModel() {
    private val _state = MutableStateFlow<Loadable<MixPage>>(Loadable.Loading)
    val state = _state.asStateFlow()

    init { load() }

    fun load() {
        _state.value = Loadable.Loading
        viewModelScope.launch {
            _state.value = runCatching { Loadable.Ready(radio.mix(id, saved?.title, saved?.subtitle?.ifBlank { null })) }
                .getOrElse { Loadable.Failed("") }
        }
    }
}

@Composable
fun MixScreen(id: String, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val vm: MixViewModel = viewModel(key = "mix-$id") {
        val lib = mono.library.state.value
        MixViewModel(mono.container.radio, id, (lib.saved + lib.recents).firstOrNull { it.kind == "mix" && it.id == id })
    }
    val state by vm.state.collectAsStateWithLifecycle()
    when (val s = state) {
        Loadable.Loading -> LoadingState()
        is Loadable.Failed -> Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.Center) {
            MessageState(stringResource(R.string.mix_load_failed), stringResource(R.string.error_check_connection), action = stringResource(R.string.action_retry), onAction = vm::load)
        }
        is Loadable.Ready -> MixContent(id, s.value, contentPadding)
    }
}

@Composable
private fun MixContent(id: String, page: MixPage, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val mix = page.mix
    val res = LocalResources.current
    val title = res.mixTitle(mix)
    val subtitle = res.mixSubtitle(mix)
    val accent by rememberAccent(mix.cover)
    val lib by mono.library.state.collectAsStateWithLifecycle()
    val player by mono.player.state.collectAsStateWithLifecycle()
    val saved = lib.isSaved("mix", id)
    val listState = rememberLazyListState()
    val playingHere = player.currentFrom == title && page.tracks.any { it.id == player.current?.id }
    val ref = ItemRef(kind = "mix", id = id, title = mix.title, subtitle = mix.subtitle, artwork = mix.cover, count = page.tracks.size)

    LaunchedEffect(id) {
        mono.library.recordRecent("mix", id, mix.title, mix.subtitle, mix.cover)
    }

    CompositionLocalProvider(LocalAccent provides accent) {
        DetailScaffold(title, listState, threshold = 700) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
                item {
                    Box(Modifier.fillMaxWidth()) {
                        if (MonoStyle.blur && Build.VERSION.SDK_INT >= 31) AsyncImage(
                            model = mix.cover,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize().blur(60.dp),
                        )
                        Box(
                            Modifier.matchParentSize().background(
                                Brush.verticalGradient(listOf(accent.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.7f), Color.Black)),
                            ),
                        )
                        Column(
                            Modifier.fillMaxWidth().statusBarsPadding().padding(top = 64.dp, start = 24.dp, end = 24.dp, bottom = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val shape = if (mix.kind == "artist") CircleShape else MonoStyle.artShape(8.dp)
                            Artwork(
                                mix.cover,
                                Modifier.fillMaxWidth(0.68f).aspectRatio(1f).monoShadow(24.dp, shape, accent).clip(shape),
                                radius = 8.dp,
                            )
                            Spacer(Modifier.height(24.dp))
                            Text(stringResource(R.string.mix_label), style = MaterialTheme.typography.labelMedium, color = Mono.Muted)
                            Spacer(Modifier.height(4.dp))
                            Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(6.dp))
                            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                pluralStringResource(R.plurals.mix_song_count, page.tracks.size, page.tracks.size),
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
                            mono.library.toggleSaved(ref)
                            mono.toast(mono.str(if (saved) R.string.toast_removed_from_library else R.string.toast_saved_to_library))
                        }) {
                            Icon(
                                if (saved) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                stringResource(if (saved) R.string.action_remove_from_library else R.string.action_save_to_library),
                                tint = if (saved) accent else Mono.Muted,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        DownloadButton(page.tracks, title)
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { mono.player.play(page.tracks, shuffle = true, from = title) }) {
                            Icon(Icons.Rounded.Shuffle, stringResource(R.string.action_shuffle), tint = Mono.Muted, modifier = Modifier.size(26.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier.size(56.dp).clip(CircleShape).background(accent).clickable {
                                if (playingHere) mono.player.toggle() else mono.player.play(page.tracks, from = title)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (playingHere && player.playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                stringResource(R.string.action_play),
                                tint = Color.Black,
                                modifier = Modifier.size(30.dp),
                            )
                        }
                    }
                }
                itemsIndexed(page.tracks) { i, t ->
                    TrackRow(t, onClick = { mono.player.play(page.tracks, i, from = title) })
                }
            }
        }
    }
}
