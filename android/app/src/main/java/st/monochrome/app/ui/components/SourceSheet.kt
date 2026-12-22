package st.monochrome.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.R
import st.monochrome.app.data.Track
import st.monochrome.app.data.byId
import st.monochrome.app.data.done
import st.monochrome.app.data.labelRes
import st.monochrome.app.data.param
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.SourceChoice

@Composable
fun SourceRow(track: Track, onDismiss: () -> Unit) {
    val resolver = LocalMono.current.container.resolver
    if (!track.playable || !resolver.canChoose(track.id)) return
    var open by remember { mutableStateOf(false) }
    MenuRow(Icons.Rounded.Dns, stringResource(R.string.source_menu, stringResource(resolver.choice(track.id).labelRes))) { open = true }
    if (open) SourceSheet(track) {
        open = false
        onDismiss()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourceSheet(track: Track, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val resolver = mono.container.resolver
    val downloads by mono.downloads.state.collectAsStateWithLifecycle()
    val quality = mono.library.quality.param
    val choice = remember { resolver.choice(track.id) }
    val options = remember { resolver.options(track.id, quality) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Mono.Raised,
        dragHandle = null,
    ) {
        Column(Modifier.navigationBarsPadding().padding(top = 20.dp, bottom = 12.dp)) {
            Text(stringResource(R.string.source_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                track.title,
                style = MaterialTheme.typography.bodyMedium,
                color = Mono.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 10.dp),
            )
            options.forEach { o ->
                val detail = when {
                    o.unavailable -> stringResource(R.string.source_unavailable)
                    o.detail != null -> o.detail
                    o.choice == SourceChoice.AUTOMATIC -> stringResource(R.string.source_automatic_detail)
                    else -> null
                }
                val pick = {
                    if (o.choice != choice || o.unavailable) mono.player.setSource(track, o.choice)
                    onDismiss()
                }
                Row(Modifier.fillMaxWidth().clickable(onClick = pick).padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(o.choice.labelRes), style = MaterialTheme.typography.bodyLarge)
                        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
                    }
                    RadioButton(o.choice == choice, pick, colors = RadioButtonDefaults.colors(selectedColor = Mono.Text, unselectedColor = Mono.Faint))
                }
            }
            if (downloads.byId[track.id]?.done == true) Text(
                stringResource(R.string.source_downloaded_note),
                style = MaterialTheme.typography.bodySmall,
                color = Mono.Faint,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}
