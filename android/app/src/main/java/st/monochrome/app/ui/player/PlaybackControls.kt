package st.monochrome.app.ui.player

import st.monochrome.app.ui.components.Quiet
import st.monochrome.app.ui.components.GlassItem
import st.monochrome.app.ui.components.GlassSheet
import st.monochrome.app.ui.components.GlassMenu
import st.monochrome.app.ui.components.GlassSplit
import androidx.compose.material.icons.outlined.Bedtime
import android.content.res.Resources
import android.os.SystemClock
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import java.text.NumberFormat
import st.monochrome.app.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BedtimeOff
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import st.monochrome.app.playback.PlaybackSettings
import st.monochrome.app.playback.SleepTimer
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Mono

private val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f)
private val SLEEP_PRESETS = listOf(15, 30, 45, 60, 90, 120)

private fun decimal(v: Double, res: Resources, digits: Int = 2): String =
    NumberFormat.getNumberInstance(res.configuration.locales[0]).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = digits
    }.format(v)

private fun speedLabel(s: Float, res: Resources): String =
    res.getString(R.string.player_speed, decimal(Math.round(s * 100) / 100.0, res))

private fun sleepPresetLabel(m: Int, res: Resources): String = when {
    m < 60 -> res.getQuantityString(R.plurals.player_sleep_preset_minutes, m, m)
    m % 60 == 0 -> res.getQuantityString(R.plurals.player_sleep_preset_hours, m / 60, m / 60)
    else -> res.getString(R.string.player_sleep_preset_hours_fraction, decimal(m / 60.0, res, 1))
}

private fun sleepMinutesLabel(m: Int, res: Resources): String {
    if (m < 60) return res.getQuantityString(R.plurals.player_sleep_minutes, m, m)
    val h = m / 60
    val r = m % 60
    return if (r == 0) res.getQuantityString(R.plurals.player_sleep_hours, h, h) else res.getString(R.string.player_sleep_hours_minutes, h, r)
}

private fun sleepRemaining(s: SleepTimer.State, now: Long): String? {
    if (s.endsAt == null) return null
    val secs = (s.remainingMs(now) + 999) / 1000
    return if (secs >= 3600) "%d:%02d".format(secs / 3600, (secs % 3600) / 60) else "%d:%02d".format(secs / 60, secs % 60)
}

@Composable
private fun sleepClock(): Pair<SleepTimer.State, Long> {
    val sleep by SleepTimer.state.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(sleep) {
        while (sleep.endsAt != null) {
            now = SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    return sleep to now
}

@Composable
fun PlaybackQuickControls() {
    val settings = PlaybackSettings.get(LocalContext.current)
    val c by settings.state.collectAsStateWithLifecycle()
    val (sleep, now) = sleepClock()
    val res = LocalResources.current
    var speedMenu by remember { mutableStateOf(false) }
    var sleepSheet by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Quiet {
            Box {
                Indicator(c.speed != 1f, Modifier.clickable { speedMenu = true }) {
                    Text(speedLabel(c.speed, res), style = MaterialTheme.typography.labelLarge, color = tint(c.speed != 1f))
                }
                GlassMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                    SPEEDS.forEach { s ->
                        GlassItem(
                            text = { Text(speedLabel(s, res), color = Mono.Text) },
                            trailingIcon = { if (s == c.speed) Icon(Icons.Rounded.Check, null, tint = Mono.Text) },
                            onClick = {
                                speedMenu = false
                                settings.update { it.copy(speed = s) }
                            },
                        )
                    }
                    GlassSplit()
                    GlassItem(
                        text = { Text(stringResource(R.string.player_preserve_pitch), color = Mono.Text) },
                        trailingIcon = {
                            Switch(c.preservePitch, { on -> settings.update { it.copy(preservePitch = on) } }, colors = monoSwitchColors())
                        },
                        onClick = { settings.update { it.copy(preservePitch = !it.preservePitch) } },
                    )
                }
            }
        }
        Indicator(sleep.active, Modifier.clickable { sleepSheet = true }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (sleep.active) Icons.Rounded.Bedtime else Icons.Outlined.Bedtime, stringResource(R.string.player_sleep_timer), tint = tint(sleep.active), modifier = Modifier.size(22.dp))
                (if (sleep.atTrackEnd) stringResource(R.string.player_sleep_end_badge) else sleepRemaining(sleep, now))?.let {
                    Spacer(Modifier.width(5.dp))
                    Text(it, style = MaterialTheme.typography.labelMedium, color = tint(true))
                }
            }
        }
    }
    if (sleepSheet) SleepTimerSheet { sleepSheet = false }
}

private fun tint(active: Boolean) = if (active) Color.White else Color.White.copy(alpha = 0.55f)

@Composable
private fun Indicator(active: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier.clip(CircleShape).heightIn(min = 48.dp).widthIn(min = 48.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        content()
        if (active) Box(
            Modifier.align(Alignment.BottomCenter).offset(y = (-5).dp).size(4.dp).clip(CircleShape).background(Color.White),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerSheet(onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val (sleep, now) = sleepClock()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val res = LocalResources.current
    var custom by remember { mutableStateOf("") }
    val minutes = custom.trim().toIntOrNull()?.takeIf { it in 1..720 }

    fun done(toast: String?) {
        toast?.let(mono.toast)
        onDismiss()
    }

    fun set(m: Int) {
        SleepTimer.set(m)
        done(res.getString(R.string.player_sleep_set_for, sleepMinutesLabel(m, res)))
    }

    GlassSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
            Column(Modifier.padding(20.dp)) {
                Text(stringResource(R.string.player_sleep_timer), style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        sleep.atTrackEnd -> stringResource(R.string.player_sleep_after_track)
                        sleep.endsAt != null -> stringResource(R.string.player_sleep_remaining, sleepRemaining(sleep, now).orEmpty())
                        else -> stringResource(R.string.player_sleep_off)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Mono.Muted,
                )
            }
            HorizontalDivider(color = Mono.Divider)
            Spacer(Modifier.height(6.dp))
            SLEEP_PRESETS.forEach { m -> Action(Icons.Rounded.Timer, sleepPresetLabel(m, res)) { set(m) } }
            Action(Icons.Rounded.MusicNote, stringResource(R.string.player_sleep_end_of_track)) {
                SleepTimer.setTrackEnd()
                done(res.getString(R.string.player_sleep_stop_after_track))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                MonoTextField(
                    value = custom,
                    onValueChange = { v -> custom = v.filter(Char::isDigit).take(3) },
                    label = stringResource(R.string.player_sleep_custom_minutes, 1, 720),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { minutes?.let(::set) }, enabled = minutes != null) {
                    Text(stringResource(R.string.player_sleep_set), color = if (minutes != null) Mono.Text else Mono.Faint)
                }
            }
            if (sleep.active) {
                HorizontalDivider(color = Mono.Divider, modifier = Modifier.padding(vertical = 6.dp))
                if (!sleep.atTrackEnd) Action(Icons.Rounded.AddCircleOutline, pluralStringResource(R.plurals.player_sleep_extend, 15, 15)) {
                    SleepTimer.extend(15)
                    done(null)
                }
                Action(Icons.Rounded.BedtimeOff, stringResource(R.string.player_sleep_turn_off), MaterialTheme.colorScheme.error) {
                    SleepTimer.cancel()
                    done(res.getString(R.string.player_sleep_turned_off))
                }
            }
        }
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, tint: Color = Mono.Muted, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
