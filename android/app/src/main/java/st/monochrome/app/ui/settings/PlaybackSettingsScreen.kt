package st.monochrome.app.ui.settings

import st.monochrome.app.ui.components.Quiet
import st.monochrome.app.ui.components.GlassItem
import st.monochrome.app.ui.components.GlassMenu
import st.monochrome.app.ui.components.GlassPage
import st.monochrome.app.ui.components.GlassTop
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import st.monochrome.app.playback.AutomixMode
import st.monochrome.app.playback.PlaybackSettings
import st.monochrome.app.playback.PreloadMode
import st.monochrome.app.playback.ReplayGainMode
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Mono
import android.content.res.Resources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import java.text.NumberFormat
import st.monochrome.app.R

@Composable
fun PlaybackSettingsScreen(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val settings = PlaybackSettings.get(LocalContext.current)
    val c by settings.state.collectAsStateWithLifecycle()

    GlassPage(stringResource(R.string.settings_group_playback)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(contentPadding)) {
            GlassTop()
            Title(stringResource(R.string.playback_settings_group_speed))
            Option(stringResource(R.string.playback_settings_speed_title), stringResource(R.string.settings_download_quality_current, PlaybackSettings.speedLabel(c.speed))) {
                if (c.speed != 1f) TextButton(onClick = { settings.update { it.copy(speed = 1f) } }) { Text(stringResource(R.string.action_reset), color = Mono.Text) }
            }
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(speedText(0.25f), style = MaterialTheme.typography.bodySmall, color = Mono.Faint)
                Slider(
                    value = c.speed,
                    onValueChange = { v -> settings.update { it.copy(speed = Math.round(v * 100) / 100f) } },
                    valueRange = PlaybackSettings.MIN_SPEED..PlaybackSettings.MAX_SPEED,
                    colors = SliderDefaults.colors(thumbColor = Mono.Text, activeTrackColor = Mono.Text, inactiveTrackColor = Mono.Line),
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
                Text(speedText(4f), style = MaterialTheme.typography.bodySmall, color = Mono.Faint)
            }
            Option(stringResource(R.string.playback_settings_pitch_title), stringResource(R.string.playback_settings_pitch_detail), onClick = { settings.update { it.copy(preservePitch = !it.preservePitch) } }) {
                Switch(c.preservePitch, { on -> settings.update { it.copy(preservePitch = on) } }, colors = monoSwitchColors())
            }
            Line()
            Title(stringResource(R.string.playback_settings_group_transitions))
            Option(stringResource(R.string.playback_settings_gapless_title), stringResource(R.string.playback_settings_gapless_detail), onClick = { settings.update { it.copy(gapless = !it.gapless) } }) {
                Switch(c.gapless, { on -> settings.update { it.copy(gapless = on) } }, colors = monoSwitchColors())
            }
            Option(stringResource(R.string.playback_settings_crossfade_title), stringResource(R.string.playback_settings_crossfade_detail), onClick = { settings.update { it.copy(crossfade = !it.crossfade) } }) {
                Switch(c.crossfade, { on -> settings.update { it.copy(crossfade = on) } }, colors = monoSwitchColors())
            }
            Option(stringResource(R.string.playback_settings_crossfade_duration_title), stringResource(R.string.playback_settings_crossfade_duration_detail), enabled = c.crossfade || c.automix) {
                val res = LocalResources.current
                Choice(seconds(c.crossfadeSeconds, res), PlaybackSettings.CROSSFADE_OPTIONS, { seconds(it, res) }, enabled = c.crossfade || c.automix) { n ->
                    settings.update { it.copy(crossfadeSeconds = n) }
                }
            }
            Option(stringResource(R.string.playback_settings_automix_title), stringResource(R.string.playback_settings_automix_detail), onClick = { settings.update { it.copy(automix = !it.automix) } }) {
                Switch(c.automix, { on -> settings.update { it.copy(automix = on) } }, colors = monoSwitchColors())
            }
            if (c.automix) {
                Option(stringResource(R.string.playback_settings_automix_style_title), stringResource(R.string.playback_settings_automix_style_detail)) {
                    LocalResources.current.let { r -> Choice(r.getString(c.automixMode.label), AutomixMode.entries, { r.getString(it.label) }) { m -> settings.update { it.copy(automixMode = m) } } }
                }
                Option(stringResource(R.string.playback_settings_automix_tempo_title), stringResource(R.string.playback_settings_automix_tempo_detail), onClick = { settings.update { it.copy(automixTempo = !it.automixTempo) } }) {
                    Switch(c.automixTempo, { on -> settings.update { it.copy(automixTempo = on) } }, colors = monoSwitchColors())
                }
            }
            Option(stringResource(R.string.playback_settings_preload_title), stringResource(R.string.playback_settings_preload_detail)) {
                LocalResources.current.let { r -> Choice(r.getString(c.preload.label), PreloadMode.entries, { r.getString(it.label) }) { m -> settings.update { it.copy(preload = m) } } }
            }
            Option(stringResource(R.string.playback_settings_preload_mobile_title), stringResource(R.string.playback_settings_preload_mobile_detail), enabled = c.preload != PreloadMode.Off, onClick = { settings.update { it.copy(preloadMobile = !it.preloadMobile) } }) {
                Switch(c.preloadMobile, { on -> settings.update { it.copy(preloadMobile = on) } }, enabled = c.preload != PreloadMode.Off, colors = monoSwitchColors())
            }
            Line()
            Title(stringResource(R.string.playback_settings_group_volume))
            Option(stringResource(R.string.playback_settings_replaygain_title), stringResource(R.string.playback_settings_replaygain_detail)) {
                LocalResources.current.let { r -> Choice(r.getString(c.replayGain.label), ReplayGainMode.entries, { r.getString(it.label) }) { m -> settings.update { it.copy(replayGain = m) } } }
            }
            Option(stringResource(R.string.playback_settings_preamp_title), stringResource(R.string.playback_settings_preamp_detail), enabled = c.replayGain != ReplayGainMode.Off) {
                val on = c.replayGain != ReplayGainMode.Off
                IconButton(enabled = on, onClick = { settings.update { it.copy(preamp = (it.preamp - 0.5f).coerceAtLeast(-15f)) } }) {
                    Icon(Icons.Rounded.Remove, stringResource(R.string.playback_settings_decrease), tint = Mono.Text)
                }
                Text(
                    stringResource(R.string.playback_settings_db_value, c.preamp),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(min = 64.dp),
                )
                IconButton(enabled = on, onClick = { settings.update { it.copy(preamp = (it.preamp + 0.5f).coerceAtMost(15f)) } }) {
                    Icon(Icons.Rounded.Add, stringResource(R.string.playback_settings_increase), tint = Mono.Text)
                }
            }
            Text(
                stringResource(R.string.playback_settings_replaygain_note),
                style = MaterialTheme.typography.bodySmall,
                color = Mono.Faint,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            Option(stringResource(R.string.playback_settings_hires_title), stringResource(R.string.playback_settings_hires_detail), onClick = { settings.update { it.copy(hiRes = !it.hiRes) } }) {
                Switch(c.hiRes, { on -> settings.update { it.copy(hiRes = on) } }, colors = monoSwitchColors())
            }
            Line()
            Title(stringResource(R.string.playback_settings_group_devices))
            val connect = mono.container.connect
            val syncOn by connect.enabled.collectAsStateWithLifecycle()
            val savedName by connect.name.collectAsStateWithLifecycle()
            var name by remember { mutableStateOf(savedName) }
            LaunchedEffect(name) {
                delay(800)
                connect.setName(name)
            }
            Option(
                stringResource(R.string.playback_settings_sync_title),
                stringResource(R.string.playback_settings_sync_detail),
                onClick = { connect.setEnabled(!syncOn) },
            ) {
                Switch(syncOn, connect::setEnabled, colors = monoSwitchColors())
            }
            if (syncOn) {
                val showOthers by connect.showOthers.collectAsStateWithLifecycle()
                Option(
                    stringResource(R.string.playback_settings_others_title),
                    stringResource(R.string.playback_settings_others_detail),
                    onClick = { connect.setShowOthers(!showOthers) },
                ) {
                    Switch(showOthers, connect::setShowOthers, colors = monoSwitchColors())
                }
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(64) },
                label = { Text(stringResource(R.string.playback_settings_device_name)) },
                singleLine = true,
                enabled = syncOn,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Mono.Text,
                    unfocusedBorderColor = Mono.Line,
                    focusedLabelColor = Mono.Text,
                    unfocusedLabelColor = Mono.Muted,
                    cursorColor = Mono.Text,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun seconds(n: Int, res: Resources) = res.getQuantityString(R.plurals.playback_settings_seconds, n, n)

@Composable
private fun speedText(s: Float): String {
    val locale = LocalConfiguration.current.locales[0]
    return stringResource(R.string.playback_settings_speed_value, NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }.format(s))
}

@Composable
private fun Title(title: String) {
    Text(
        title.uppercase(LocalConfiguration.current.locales[0]),
        style = MaterialTheme.typography.labelSmall,
        color = Mono.Muted,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun Line() {
    HorizontalDivider(color = Mono.Divider, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun Option(
    title: String,
    subtitle: String,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .alpha(if (enabled) 1f else 0.4f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
        trailing()
    }
}

@Composable
private fun <T> Choice(label: String, options: List<T>, name: (T) -> String, enabled: Boolean = true, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Quiet {
        Box {
            TextButton(onClick = { open = true }, enabled = enabled) {
                Text(label, color = Mono.Text)
                Icon(Icons.Rounded.UnfoldMore, null, tint = Mono.Muted, modifier = Modifier.padding(start = 4.dp))
            }
            GlassMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { o ->
                    GlassItem(text = { Text(name(o), color = Mono.Text) }, onClick = {
                        open = false
                        onPick(o)
                    })
                }
            }
        }
    }
}
