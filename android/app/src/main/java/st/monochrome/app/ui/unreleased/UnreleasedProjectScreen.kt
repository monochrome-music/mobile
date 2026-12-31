package st.monochrome.app.ui.unreleased

import androidx.compose.animation.animateContentSize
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
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.MusicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import st.monochrome.app.ui.components.SelectableTracks
import st.monochrome.app.R
import st.monochrome.app.data.CoverArt
import st.monochrome.app.data.UnreleasedApi
import st.monochrome.app.data.UnreleasedProject
import st.monochrome.app.data.albumId
import st.monochrome.app.data.artistLine
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.UnreleasedArtistRoute
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.DetailScaffold
import st.monochrome.app.ui.components.DownloadButton
import st.monochrome.app.ui.components.Leading
import st.monochrome.app.ui.components.Loadable
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.SectionHeader
import st.monochrome.app.ui.components.TrackRow
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.contrasting
import st.monochrome.app.ui.theme.rememberAccent

class UnreleasedProjectViewModel(private val api: UnreleasedApi, private val sheetId: String, private val era: String) : ViewModel() {
    private val _state = MutableStateFlow<Loadable<UnreleasedProject>>(Loadable.Loading)
    val state = _state.asStateFlow()

    init { load() }

    fun load() {
        _state.value = Loadable.Loading
        viewModelScope.launch {
            _state.value = try {
                Loadable.Ready(api.project(sheetId, era))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Loadable.Failed("")
            }
        }
    }
}

@Composable
fun UnreleasedProjectScreen(sheetId: String, era: String, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val vm: UnreleasedProjectViewModel = viewModel(key = "unreleased-$sheetId/$era") { UnreleasedProjectViewModel(mono.container.unreleased, sheetId, era) }
    val state by vm.state.collectAsStateWithLifecycle()
    when (val s = state) {
        Loadable.Loading -> PendingLoading()
        is Loadable.Failed -> PendingFailed(vm::load)
        is Loadable.Ready -> UnreleasedProjectContent(s.value, contentPadding)
    }
}

@Composable
private fun UnreleasedProjectContent(page: UnreleasedProject, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val artist = page.artist
    val era = page.era
    val cover = CoverArt.of(era.cover, album = era.albumId(artist.sheetId))
    val accent by rememberAccent(cover)
    val player by mono.player.state.collectAsStateWithLifecycle()
    val queue = remember(page) { page.tracks.filter { it.playable } }
    val playingHere = queue.any { it.id == player.current?.id }
    val listState = rememberLazyListState()
    var expanded by rememberSaveable { mutableStateOf(false) }

    CompositionLocalProvider(LocalAccent provides accent) {
        SelectableTracks(page.tracks)
        DetailScaffold(era.name, listState, threshold = 700) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
                item(key = "header") {
                    Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(accent.copy(alpha = 0.55f), Mono.Black)))) {
                        Column(
                            Modifier.fillMaxWidth().statusBarsPadding().padding(top = 64.dp, start = 24.dp, end = 24.dp, bottom = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Artwork(cover, Modifier.fillMaxWidth(0.68f).aspectRatio(1f), radius = 8.dp, fallback = artist.image)
                            Spacer(Modifier.height(24.dp))
                            Text(era.name, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                artist.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = accent,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.clickable { mono.navigate(UnreleasedArtistRoute(artist.sheetId)) },
                            )
                            era.timeline?.let {
                                Spacer(Modifier.height(4.dp))
                                Text(it, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, textAlign = TextAlign.Center)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                listOf(
                                    pluralStringResource(R.plurals.common_song_count, page.tracks.size, page.tracks.size),
                                    pluralStringResource(R.plurals.unreleased_available_count, queue.size, queue.size),
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Mono.Muted,
                            )
                        }
                    }
                }
                if (queue.isNotEmpty()) item(key = "actions") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { mono.addToPlaylist(queue) }) {
                            Icon(Icons.Rounded.AddCircleOutline, stringResource(R.string.track_menu_add_to_playlist), tint = Mono.Muted, modifier = Modifier.size(28.dp))
                        }
                        DownloadButton(queue, era.name)
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { mono.player.play(queue, shuffle = true, from = era.name) }) {
                            Icon(Icons.Rounded.Shuffle, stringResource(R.string.action_shuffle), tint = Mono.Muted, modifier = Modifier.size(26.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier.size(56.dp).clip(CircleShape).background(accent).clickable {
                                if (playingHere) mono.player.toggle() else mono.player.play(queue, from = era.name)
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
                era.description?.let { d ->
                    item(key = "description") {
                        Text(
                            d,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Mono.Muted,
                            maxLines = if (expanded) Int.MAX_VALUE else 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 20.dp, vertical = 8.dp).animateContentSize(),
                        )
                    }
                }
                if (page.tracks.isEmpty()) item(key = "empty") {
                    MessageState(stringResource(R.string.unreleased_no_tracks), icon = Icons.Rounded.MusicOff)
                }
                itemsIndexed(page.tracks, key = { _, t -> t.id }) { i, t ->
                    val sameArtist = t.artistLine == artist.name
                    TrackRow(
                        t,
                        onClick = { mono.playUnreleased(page.tracks, t, era.name) },
                        leading = Leading.Number,
                        index = i,
                        showArtist = !sameArtist,
                        showDuration = sameArtist && t.durationMs > 0,
                    )
                }
                if (page.others.isNotEmpty()) {
                    item(key = "more") { SectionHeader(stringResource(R.string.unreleased_more_from, artist.name)) }
                    eraGrid(artist, page.others, mono)
                }
                item(key = "end") { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}
