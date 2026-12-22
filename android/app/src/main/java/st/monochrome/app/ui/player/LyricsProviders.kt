package st.monochrome.app.ui.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import st.monochrome.app.R
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.LyricsProvider

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsProvidersSheet(onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = Mono.Raised) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Text(stringResource(R.string.lyrics_providers), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            LyricsProvidersList()
        }
    }
}

@Composable
fun LyricsProvidersList() {
    val lyrics = LocalMono.current.container.lyrics
    var providers by remember { mutableStateOf(lyrics.providers()) }
    fun save(next: List<LyricsProvider>) {
        lyrics.setProviders(next)
        providers = lyrics.providers()
    }
    fun move(i: Int, by: Int) {
        val j = i + by
        if (j !in providers.indices) return
        save(providers.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t })
    }
    Column {
        providers.forEachIndexed { i, p ->
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = Mono.Faint, modifier = Modifier.width(22.dp))
                Text(p.name, style = MaterialTheme.typography.titleMedium, color = if (p.enabled) Mono.Text else Mono.Faint, modifier = Modifier.weight(1f))
                IconButton(onClick = { move(i, -1) }, enabled = i > 0) { Icon(Icons.Rounded.KeyboardArrowUp, stringResource(R.string.lyrics_move_up)) }
                IconButton(onClick = { move(i, 1) }, enabled = i < providers.lastIndex) { Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.lyrics_move_down)) }
                Switch(checked = p.enabled, onCheckedChange = { on -> save(providers.toMutableList().also { it[i] = p.copy(enabled = on) }) }, colors = monoSwitchColors())
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.lyrics_providers_hint), style = MaterialTheme.typography.bodySmall, color = Mono.Faint, modifier = Modifier.weight(1f))
            TextButton(onClick = { save(emptyList()) }) { Text(stringResource(R.string.lyrics_providers_reset), color = Mono.Text) }
        }
    }
}
