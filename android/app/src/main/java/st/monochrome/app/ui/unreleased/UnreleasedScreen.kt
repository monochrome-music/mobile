package st.monochrome.app.ui.unreleased

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import st.monochrome.app.R
import st.monochrome.app.data.UnreleasedApi
import st.monochrome.app.data.UnreleasedArtist
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.UnreleasedArtistRoute
import st.monochrome.app.ui.components.Loadable
import st.monochrome.app.ui.components.LoadingState
import st.monochrome.app.ui.components.MediaCard
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.theme.Mono

private const val ARTISTGRID_URL = "https://artistgrid.cx"

class UnreleasedViewModel(private val api: UnreleasedApi) : ViewModel() {
    val query = MutableStateFlow("")
    private val _state = MutableStateFlow<Loadable<List<UnreleasedArtist>>>(Loadable.Loading)
    val state = _state.asStateFlow()

    init { load() }

    fun load() {
        _state.value = Loadable.Loading
        viewModelScope.launch {
            _state.value = try {
                Loadable.Ready(api.artists())
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Loadable.Failed("")
            }
        }
    }
}

@Composable
fun UnreleasedScreen(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val vm: UnreleasedViewModel = viewModel { UnreleasedViewModel(mono.container.unreleased) }
    val state by vm.state.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val links = LocalUriHandler.current
    val shown = remember(state, query) {
        val q = query.trim()
        (state as? Loadable.Ready)?.value.orEmpty().filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
        item(key = "bar") {
            Row(Modifier.statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = mono.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back), tint = Mono.Text) }
                Text(stringResource(R.string.unreleased_title), style = MaterialTheme.typography.titleLarge)
            }
        }
        item(key = "search") { SearchField(query, stringResource(R.string.unreleased_search_artists)) { vm.query.value = it } }
        item(key = "credit") {
            Text(
                stringResource(R.string.unreleased_credit),
                style = MaterialTheme.typography.bodySmall,
                color = Mono.Muted,
                modifier = Modifier.clickable { runCatching { links.openUri(ARTISTGRID_URL) } }.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
        when (state) {
            Loadable.Loading -> item(key = "loading") { LoadingState(Modifier.padding(top = 48.dp)) }
            is Loadable.Failed -> item(key = "failed") {
                MessageState(stringResource(R.string.unreleased_load_failed), stringResource(R.string.error_check_connection), action = stringResource(R.string.action_retry), onAction = vm::load)
            }
            is Loadable.Ready -> if (shown.isEmpty()) item(key = "empty") {
                MessageState(stringResource(R.string.unreleased_no_artists), icon = Icons.Rounded.SearchOff)
            } else items(shown.chunked(2), key = { it.first().sheetId }) { pair ->
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    pair.forEach { a ->
                        MediaCard(a.name, null, a.image, { focusManager.clearFocus(); mono.navigate(UnreleasedArtistRoute(a.sheetId)) }, Modifier.weight(1f), width = Dp.Unspecified, circle = true)
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        item(key = "end") { Spacer(Modifier.height(24.dp)) }
    }
}
