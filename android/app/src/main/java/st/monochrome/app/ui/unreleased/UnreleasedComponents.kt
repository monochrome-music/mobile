package st.monochrome.app.ui.unreleased

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import st.monochrome.app.R
import st.monochrome.app.data.CoverArt
import st.monochrome.app.data.Track
import st.monochrome.app.data.UnreleasedArtist
import st.monochrome.app.data.UnreleasedEra
import st.monochrome.app.data.albumId
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.MonoActions
import st.monochrome.app.ui.UnreleasedProjectRoute
import st.monochrome.app.ui.components.LoadingState
import st.monochrome.app.ui.components.MediaCard
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.theme.Mono

@Composable
internal fun SearchField(query: String, placeholder: String, onChange: (String) -> Unit) {
    val focusManager = LocalFocusManager.current
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().height(50.dp).clip(RoundedCornerShape(12.dp)).background(Mono.Elevated).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = Mono.Muted)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(placeholder, color = Mono.Faint, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = Mono.Text),
                cursorBrush = SolidColor(Mono.Text),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) {
            Icon(Icons.Rounded.Close, stringResource(R.string.action_clear), tint = Mono.Muted)
        }
    }
}

@Composable
internal fun Pending(content: @Composable () -> Unit) {
    val mono = LocalMono.current
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
        IconButton(onClick = mono.back, modifier = Modifier.padding(4.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back), tint = Mono.Text)
        }
    }
}

@Composable
internal fun PendingLoading() = Pending { LoadingState() }

@Composable
internal fun PendingFailed(retry: () -> Unit) = Pending {
    MessageState(stringResource(R.string.unreleased_load_failed), stringResource(R.string.error_check_connection), action = stringResource(R.string.action_retry), onAction = retry)
}

internal fun LazyListScope.eraGrid(artist: UnreleasedArtist, eras: List<UnreleasedEra>, mono: MonoActions) {
    items(eras.chunked(2), key = { "era-" + it.first().name }) { pair ->
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            pair.forEach { e ->
                MediaCard(
                    e.name,
                    pluralStringResource(R.plurals.unreleased_available_count, e.availableCount.toInt(), e.availableCount.toInt()),
                    CoverArt.of(e.cover, album = e.albumId(artist.sheetId)),
                    { mono.navigate(UnreleasedProjectRoute(artist.sheetId, e.name)) },
                    Modifier.weight(1f),
                    width = Dp.Unspecified,
                    fallback = artist.image,
                )
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

internal fun MonoActions.playUnreleased(tracks: List<Track>, track: Track, from: String) {
    if (!track.playable) return toast(str(R.string.playback_error_stream_unavailable))
    val queue = tracks.filter { it.playable }
    player.play(queue, queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0), from = from)
}
