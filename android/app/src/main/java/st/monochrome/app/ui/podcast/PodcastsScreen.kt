package st.monochrome.app.ui.podcast

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import st.monochrome.app.R
import st.monochrome.app.data.CoverArt
import st.monochrome.app.data.PodcastGenre
import st.monochrome.app.data.PodcastSearch
import st.monochrome.app.data.PodcastShow
import st.monochrome.app.data.PodcastsApi
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.PodcastShowRoute
import st.monochrome.app.ui.components.Loadable
import st.monochrome.app.ui.components.LoadingState
import st.monochrome.app.ui.components.MediaCard
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.SectionHeader
import st.monochrome.app.ui.search.ListRow
import st.monochrome.app.ui.theme.Mono

@OptIn(FlowPreview::class)
class PodcastsViewModel(private val api: PodcastsApi) : ViewModel() {
    val genres = MutableStateFlow<List<PodcastGenre>>(emptyList())
    val genre = MutableStateFlow<Int?>(null)
    val query = MutableStateFlow("")
    private val _top = MutableStateFlow<Loadable<List<PodcastShow>>>(Loadable.Loading)
    val top = _top.asStateFlow()
    private val _results = MutableStateFlow<Loadable<PodcastSearch>?>(null)
    val results = _results.asStateFlow()
    private var topJob: Job? = null

    init {
        viewModelScope.launch { genres.value = runCatching { api.genres() }.getOrDefault(emptyList()) }
        loadTop()
        viewModelScope.launch {
            query.map { it.trim() }.distinctUntilChanged().debounce(320).collectLatest { q ->
                if (q.isEmpty()) {
                    _results.value = null
                    return@collectLatest
                }
                if (_results.value !is Loadable.Ready) _results.value = Loadable.Loading
                _results.value = try {
                    Loadable.Ready(api.search(q))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Loadable.Failed("")
                }
            }
        }
    }

    fun select(id: Int?) {
        if (genre.value == id) return
        genre.value = id
        loadTop()
    }

    fun loadTop() {
        topJob?.cancel()
        _top.value = Loadable.Loading
        val g = genre.value
        topJob = viewModelScope.launch {
            if (genres.value.isEmpty()) runCatching { api.genres() }.onSuccess { genres.value = it }
            _top.value = try {
                Loadable.Ready(api.top(g))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Loadable.Failed("")
            }
        }
    }

    fun retrySearch() {
        val q = query.value
        query.value = ""
        query.value = q
    }
}

@Composable
fun PodcastsScreen(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val vm: PodcastsViewModel = viewModel { PodcastsViewModel(mono.container.podcasts) }
    val query by vm.query.collectAsStateWithLifecycle()
    val genres by vm.genres.collectAsStateWithLifecycle()
    val genre by vm.genre.collectAsStateWithLifecycle()
    val top by vm.top.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val open = { s: PodcastShow -> focusManager.clearFocus(); mono.navigate(PodcastShowRoute(s.id)) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
        item(key = "bar") {
            Row(Modifier.statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = mono.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back), tint = Mono.Text) }
                Text(stringResource(R.string.podcasts_title), style = MaterialTheme.typography.titleLarge)
            }
        }
        item(key = "search") {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().height(50.dp).clip(RoundedCornerShape(12.dp)).background(Mono.Elevated).padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = Mono.Muted)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text(stringResource(R.string.podcasts_search_placeholder), color = Mono.Faint, style = MaterialTheme.typography.bodyLarge)
                    BasicTextField(
                        value = query,
                        onValueChange = { vm.query.value = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Mono.Text),
                        cursorBrush = SolidColor(Mono.Text),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) IconButton(onClick = { vm.query.value = "" }) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.action_clear), tint = Mono.Muted)
                }
            }
        }
        when (val r = results) {
            null -> browse(genres, genre, top, vm::select, vm::loadTop, open)
            Loadable.Loading -> item(key = "loading") { LoadingState(Modifier.padding(top = 48.dp)) }
            is Loadable.Failed -> item(key = "failed") {
                MessageState(stringResource(R.string.podcasts_search_failed), stringResource(R.string.error_check_connection), action = stringResource(R.string.action_retry), onAction = vm::retrySearch)
            }
            is Loadable.Ready -> searchResults(r.value, query.trim(), open)
        }
        item(key = "end") { Spacer(Modifier.height(24.dp)) }
    }
}

private fun LazyListScope.browse(
    genres: List<PodcastGenre>,
    selected: Int?,
    top: Loadable<List<PodcastShow>>,
    onSelect: (Int?) -> Unit,
    retry: () -> Unit,
    open: (PodcastShow) -> Unit,
) {
    if (genres.isNotEmpty()) item(key = "genres") {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 12.dp),
        ) {
            item(key = 0) { GenreChip(stringResource(R.string.home_genre_all), selected == null) { onSelect(null) } }
            items(genres, key = { it.id }) { g -> GenreChip(g.name, selected == g.id) { onSelect(g.id) } }
        }
    }
    item(key = "topHeader") { SectionHeader(stringResource(R.string.podcasts_top_shows)) }
    when (top) {
        Loadable.Loading -> item(key = "topLoading") { LoadingState(Modifier.padding(top = 48.dp)) }
        is Loadable.Failed -> item(key = "topFailed") {
            MessageState(stringResource(R.string.podcasts_load_failed), stringResource(R.string.error_check_connection), action = stringResource(R.string.action_retry), onAction = retry)
        }
        is Loadable.Ready -> if (top.value.isEmpty()) item(key = "topEmpty") {
            MessageState(stringResource(R.string.podcasts_empty), icon = Icons.Rounded.Podcasts)
        } else items(top.value.chunked(2), key = { it.first().id }) { pair ->
            Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                pair.forEach { s -> MediaCard(s.title, s.author, CoverArt.of(s.image, album = s.id), { open(s) }, Modifier.weight(1f), width = Dp.Unspecified) }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

private fun LazyListScope.searchResults(r: PodcastSearch, query: String, open: (PodcastShow) -> Unit) {
    if (r.shows.isEmpty() && r.episodes.isEmpty()) {
        item(key = "empty") { MessageState(stringResource(R.string.podcasts_no_results, query), icon = Icons.Rounded.SearchOff) }
        return
    }
    if (r.shows.isNotEmpty()) {
        item(key = "showsHeader") { SectionHeader(stringResource(R.string.podcasts_shows)) }
        items(r.shows, key = { "s" + it.id }) { s ->
            ListRow(CoverArt.of(s.image, album = s.id), s.title, s.author ?: stringResource(R.string.podcast_kind), explicit = s.explicit) { open(s) }
        }
    }
    if (r.episodes.isNotEmpty()) {
        item(key = "episodesHeader") { SectionHeader(stringResource(R.string.podcasts_episodes)) }
        itemsIndexed(r.episodes, key = { _, e -> "e" + e.id }) { i, e ->
            val mono = LocalMono.current
            EpisodeRow(e, showShow = true) { mono.player.play(r.episodes.map { it.track }, i, from = e.showTitle) }
        }
    }
}

@Composable
private fun GenreChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape)
            .background(if (selected) Mono.Text else Mono.Elevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (selected) Mono.Black else Mono.Text, maxLines = 1)
    }
}
