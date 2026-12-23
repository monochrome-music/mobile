package st.monochrome.app.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Check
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import st.monochrome.app.R
import st.monochrome.app.data.ArtistPage
import st.monochrome.app.data.CatalogApi
import st.monochrome.app.data.UnreleasedArtist
import st.monochrome.app.data.artistIds
import st.monochrome.app.i18n.UiText
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.UnreleasedArtistRoute
import st.monochrome.app.ui.components.AlbumRow
import st.monochrome.app.ui.components.DetailScaffold
import st.monochrome.app.ui.components.EntityMenuButton
import st.monochrome.app.ui.components.EntityTarget
import st.monochrome.app.ui.components.Leading
import st.monochrome.app.ui.components.Loadable
import st.monochrome.app.ui.components.LoadingState
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.PillButton
import st.monochrome.app.ui.mix.RadioMixButtons
import st.monochrome.app.ui.components.SectionHeader
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.contrasting
import st.monochrome.app.ui.theme.rememberAccent

class ArtistViewModel(private val api: CatalogApi, private val id: String) : ViewModel() {
    private val _state = MutableStateFlow<Loadable<ArtistPage>>(Loadable.Loading)
    val state = _state.asStateFlow()

    init { load() }

    fun load() {
        _state.value = Loadable.Loading
        viewModelScope.launch {
            _state.value = runCatching { Loadable.Ready(api.artist(id)) }.getOrElse { Loadable.Failed(UiText.Res(R.string.artist_load_failed)) }
            repeat(3) {
                if ((_state.value as? Loadable.Ready)?.value?.partial != true) return@launch
                delay(4_000)
                runCatching { api.artist(id) }.onSuccess { _state.value = Loadable.Ready(it) }
            }
        }
    }
}

@Composable
fun ArtistScreen(id: String, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val vm: ArtistViewModel = viewModel(key = "artist-$id") { ArtistViewModel(mono.container.catalog, id) }
    val state by vm.state.collectAsStateWithLifecycle()
    when (val s = state) {
        Loadable.Loading -> LoadingState()
        is Loadable.Failed -> Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.Center) {
            MessageState(s.message, stringResource(R.string.error_check_connection), action = stringResource(R.string.action_retry), onAction = vm::load)
        }
        is Loadable.Ready -> ArtistContent(s.value, contentPadding)
    }
}

@Composable
private fun ArtistContent(page: ArtistPage, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val artist = page.artist
    val hero = page.banner ?: artist.avatar
    val accent by rememberAccent(artist.avatar ?: hero)
    val lib by mono.library.state.collectAsStateWithLifecycle()
    val player by mono.player.state.collectAsStateWithLifecycle()
    val following = artist.id in lib.artistIds
    val listState = rememberLazyListState()
    val playingHere = page.topTracks.any { it.id == player.current?.id }
    val extras = rememberArtistExtras(artist)
    val popular = rememberPopular(page)
    val similar = rememberSimilarArtists(artist)
    val unreleased by produceState<UnreleasedArtist?>(null, artist.id) { value = runCatching { mono.container.unreleased.find(artist.name) }.getOrNull() }
    var libraryOpen by rememberSaveable { mutableStateOf(false) }
    var showBio by remember { mutableStateOf(false) }
    var showDiscography by remember { mutableStateOf(false) }

    LaunchedEffect(artist.id) {
        mono.library.recordRecent("artist", artist.id, artist.name, "", artist.avatar)
    }

    CompositionLocalProvider(LocalAccent provides accent) {
        DetailScaffold(artist.name, listState, accent, threshold = 520) {
            EntityMenuButton(EntityTarget.OfArtist(artist))
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
                item {
                    Box(Modifier.fillMaxWidth().height(380.dp).clipToBounds()) {
                        AsyncImage(
                            model = hero,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().graphicsLayer {
                                val offset = if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset else 0
                                translationY = offset * 0.45f
                            },
                        )
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.25f), 0.55f to Color.Transparent, 1f to Mono.Black),
                            ),
                        )
                        Text(
                            artist.name,
                            style = MaterialTheme.typography.displayMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp, vertical = 12.dp),
                        )
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillButton(
                            stringResource(if (following) R.string.artist_following else R.string.artist_follow),
                            icon = if (following) Icons.Rounded.Check else null,
                        ) { mono.library.toggleArtist(artist) }
                        RadioMixButtons("artist", artist.name, id = artist.id, mixArtist = artist.id)
                        Spacer(Modifier.weight(1f))
                        if (page.topTracks.isNotEmpty()) {
                            IconButton(onClick = { mono.player.play(page.topTracks, shuffle = true, from = page.artist.name) }) {
                                Icon(Icons.Rounded.Shuffle, stringResource(R.string.action_shuffle), tint = Mono.Muted, modifier = Modifier.size(26.dp))
                            }
                            Spacer(Modifier.width(8.dp))
                            Box(
                                Modifier.size(56.dp).clip(CircleShape).background(accent).clickable {
                                    if (playingHere) mono.player.toggle() else mono.player.play(page.topTracks, from = page.artist.name)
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
                }
                artistAbout(extras) { showBio = true }
                popularTracks(popular, page.artist.name, mono)
                inLibrary(artist, lib, libraryOpen, { libraryOpen = !libraryOpen }, mono)
                if (page.albums.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.artist_albums)) }
                    item { AlbumRow(page.albums, { mono.open(it) }, showArtist = false) }
                }
                if (page.singles.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.artist_singles_eps)) }
                    item { AlbumRow(page.singles, { mono.open(it) }, showArtist = false) }
                }
                if (page.compilations.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.artist_compilations)) }
                    item { AlbumRow(page.compilations, { mono.open(it) }, showArtist = false) }
                }
                unreleased?.let { u ->
                    item(key = "unreleased") {
                        PillButton(stringResource(R.string.unreleased_title), Modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp), icon = Icons.Rounded.Album) { mono.navigate(UnreleasedArtistRoute(u.sheetId)) }
                    }
                }
                similarArtists(similar, mono)
                if (page.albums.isNotEmpty() || page.singles.isNotEmpty()) discographyButton { showDiscography = true }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
    if (showBio) extras?.bio?.let { BioSheet(artist.name, it, extras.bioSource) { showBio = false } }
    if (showDiscography) DiscographySheet(artist) { showDiscography = false }
}
