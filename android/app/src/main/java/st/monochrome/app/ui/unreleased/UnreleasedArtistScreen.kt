package st.monochrome.app.ui.unreleased

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import st.monochrome.app.ui.components.SelectableTracks
import st.monochrome.app.R
import st.monochrome.app.data.Track
import st.monochrome.app.data.UnreleasedApi
import st.monochrome.app.data.UnreleasedArtistPage
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.DetailScaffold
import st.monochrome.app.ui.components.Loadable
import st.monochrome.app.ui.components.LoadingState
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.PillButton
import st.monochrome.app.ui.components.SectionHeader
import st.monochrome.app.ui.components.TrackRow
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.rememberAccent

@OptIn(FlowPreview::class)
class UnreleasedArtistViewModel(private val api: UnreleasedApi, private val sheetId: String) : ViewModel() {
    val query = MutableStateFlow("")
    private val _state = MutableStateFlow<Loadable<UnreleasedArtistPage>>(Loadable.Loading)
    val state = _state.asStateFlow()
    private val _results = MutableStateFlow<Loadable<List<Track>>?>(null)
    val results = _results.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            query.map { it.trim() }.distinctUntilChanged().debounce(250).collectLatest { q ->
                if (q.isEmpty()) {
                    _results.value = null
                    return@collectLatest
                }
                if (_results.value !is Loadable.Ready) _results.value = Loadable.Loading
                _results.value = try {
                    Loadable.Ready(api.search(sheetId, q))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Loadable.Failed("")
                }
            }
        }
    }

    fun load() {
        _state.value = Loadable.Loading
        viewModelScope.launch {
            _state.value = try {
                Loadable.Ready(api.artist(sheetId))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Loadable.Failed("")
            }
        }
    }

    fun retrySearch() {
        val q = query.value
        viewModelScope.launch {
            _results.value = Loadable.Loading
            _results.value = runCatching { Loadable.Ready(api.search(sheetId, q)) }.getOrElse { Loadable.Failed("") }
        }
    }
}

@Composable
fun UnreleasedArtistScreen(sheetId: String, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val vm: UnreleasedArtistViewModel = viewModel(key = "unreleased-$sheetId") { UnreleasedArtistViewModel(mono.container.unreleased, sheetId) }
    val state by vm.state.collectAsStateWithLifecycle()
    when (val s = state) {
        Loadable.Loading -> PendingLoading()
        is Loadable.Failed -> PendingFailed(vm::load)
        is Loadable.Ready -> UnreleasedArtistContent(s.value, vm, contentPadding)
    }
}

@Composable
private fun UnreleasedArtistContent(page: UnreleasedArtistPage, vm: UnreleasedArtistViewModel, contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val artist = page.artist
    val accent by rememberAccent(artist.image)
    val query by vm.query.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    CompositionLocalProvider(LocalAccent provides accent) {
        SelectableTracks((results as? Loadable.Ready)?.value.orEmpty())
        DetailScaffold(artist.name, listState, threshold = 520) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
                item(key = "header") {
                    Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(accent.copy(alpha = 0.55f), Mono.Black)))) {
                        Column(
                            Modifier.fillMaxWidth().statusBarsPadding().padding(top = 64.dp, start = 24.dp, end = 24.dp, bottom = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Artwork(artist.image, Modifier.fillMaxWidth(0.5f).aspectRatio(1f), circle = true)
                            Spacer(Modifier.height(20.dp))
                            Text(artist.name, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                pluralStringResource(R.plurals.unreleased_project_count, page.eras.size, page.eras.size),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Mono.Muted,
                            )
                            if (page.eras.any { it.availableCount > 0u }) {
                                Spacer(Modifier.height(16.dp))
                                PillButton(stringResource(R.string.action_shuffle), filled = true, icon = Icons.Rounded.Shuffle) {
                                    scope.launch {
                                        val tracks = runCatching { mono.container.unreleased.shuffle(artist.sheetId) }.getOrDefault(emptyList())
                                        if (tracks.isEmpty()) mono.toast(mono.str(R.string.unreleased_load_failed))
                                        else mono.player.play(tracks, from = artist.name)
                                    }
                                }
                            }
                        }
                    }
                }
                item(key = "search") { SearchField(query, stringResource(R.string.unreleased_search_songs)) { vm.query.value = it } }
                when (val r = results) {
                    null -> {
                        item(key = "projects") { SectionHeader(stringResource(R.string.unreleased_projects)) }
                        eraGrid(artist, page.eras, mono)
                    }
                    Loadable.Loading -> item(key = "loading") { LoadingState(Modifier.padding(top = 48.dp)) }
                    is Loadable.Failed -> item(key = "failed") {
                        MessageState(stringResource(R.string.unreleased_load_failed), stringResource(R.string.error_check_connection), action = stringResource(R.string.action_retry), onAction = vm::retrySearch)
                    }
                    is Loadable.Ready -> if (r.value.isEmpty()) item(key = "empty") {
                        MessageState(stringResource(R.string.unreleased_no_songs), icon = Icons.Rounded.SearchOff)
                    } else items(r.value, key = { it.id }) { t ->
                        TrackRow(t, onClick = { mono.playUnreleased(r.value, t, artist.name) })
                    }
                }
                item(key = "end") { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}
