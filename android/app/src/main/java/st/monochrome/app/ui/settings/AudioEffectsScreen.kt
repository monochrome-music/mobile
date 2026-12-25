package st.monochrome.app.ui.settings

import st.monochrome.app.ui.components.Quiet
import st.monochrome.app.ui.components.GlassItem
import st.monochrome.app.ui.components.GlassMenu
import st.monochrome.app.ui.components.GlassPage
import st.monochrome.app.ui.components.GlassTop
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import st.monochrome.app.playback.AudioEffects
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.CrossfeedLevel
import st.monochrome.core.DspSettings
import st.monochrome.core.EqBand
import st.monochrome.core.FilterKind
import st.monochrome.core.FreqPoint
import st.monochrome.core.HeadphoneEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import java.text.NumberFormat
import java.util.Locale
import st.monochrome.app.R
import androidx.annotation.StringRes

@Composable
fun AudioEffectsRow() {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.audio_effects_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.audio_effects_row_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
    }
    if (open) {
        Dialog(
            onDismissRequest = { open = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            AudioEffectsScreen(onBack = { open = false })
        }
    }
}

@Composable
private fun FxGroup(title: String) {
    Text(
        title.uppercase(LocalConfiguration.current.locales[0]),
        style = MaterialTheme.typography.labelSmall,
        color = Mono.Muted,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun FxDivider() {
    HorizontalDivider(color = Mono.Divider, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun FxSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = monoSwitchColors())
    }
}

@Composable
private fun sliderColors() = SliderDefaults.colors(thumbColor = Mono.Text, activeTrackColor = Mono.Text, inactiveTrackColor = Mono.Line)

@Composable
private fun FxSlider(title: String, value: Double, range: ClosedFloatingPointRange<Float>, label: String, onChange: (Double) -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(label, style = MaterialTheme.typography.labelMedium, color = Mono.Muted)
        }
        Slider(value = value.toFloat(), onValueChange = { onChange(it.toDouble()) }, valueRange = range, colors = sliderColors())
    }
}

@Composable
private fun Chip(title: String, on: Boolean, onClick: () -> Unit) {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = if (on) Color.Black else Mono.Text,
        modifier = Modifier.background(if (on) Mono.Text else Mono.Elevated, CircleShape).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun <T> FxMenu(title: String, options: List<Pair<T, String>>, selected: T, modifier: Modifier, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Quiet {
        Box(modifier) {
            Column(
                Modifier.fillMaxWidth().background(Mono.Raised, RoundedCornerShape(10.dp)).clickable { expanded = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(title.uppercase(LocalConfiguration.current.locales[0]), style = MaterialTheme.typography.labelSmall, color = Mono.Faint)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(options.firstOrNull { it.first == selected }?.second ?: "", style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                    Icon(Icons.Rounded.UnfoldMore, null, tint = Mono.Muted, modifier = Modifier.size(14.dp))
                }
            }
            GlassMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (v, label) ->
                    GlassItem(
                        text = { Text(label, color = Mono.Text) },
                        trailingIcon = { if (v == selected) Icon(Icons.Rounded.Check, null, tint = Mono.Text) },
                        onClick = { expanded = false; onSelect(v) },
                    )
                }
            }
        }
    }
}

private fun formatHz(f: Double, locale: Locale): String {
    val n = NumberFormat.getNumberInstance(locale).apply { isGroupingUsed = false }
    if (f < 1000) return n.apply { maximumFractionDigits = 0 }.format(f)
    return n.apply { maximumFractionDigits = if (f >= 10000) 0 else 1 }.format(f / 1000) + "k"
}

@Composable
private fun formatDb(v: Double): String =
    stringResource(R.string.audio_effects_db_value, (if (v > 0) "+" else "") + String.format(LocalConfiguration.current.locales[0], "%.1f", v))

@Composable
private fun EqGraph(eq: List<FreqPoint>, measurement: List<FreqPoint>, target: List<FreqPoint>, corrected: List<FreqPoint>, enabled: Boolean) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = Mono.Faint, fontSize = 9.sp)
    Canvas(Modifier.fillMaxWidth().height(180.dp).background(Mono.Surface, RoundedCornerShape(12.dp))) {
        val all = eq + measurement + target + corrected
        val range = ceil(all.maxOfOrNull { abs(it.gain) } ?: 0.0).coerceIn(12.0, 36.0)
        fun x(f: Double) = (log10(f / 20) / 3).toFloat() * size.width
        fun y(d: Double) = (0.5 - d.coerceIn(-range, range) / (2 * range)).toFloat() * size.height
        listOf(50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0).forEach {
            drawLine(Mono.Line, Offset(x(it), 0f), Offset(x(it), size.height), 1f)
        }
        listOf(-range, -range / 2, range / 2, range).forEach { drawLine(Mono.Line, Offset(0f, y(it)), Offset(size.width, y(it)), 1f) }
        drawLine(Mono.Faint, Offset(0f, y(0.0)), Offset(size.width, y(0.0)), 1f)
        listOf(100.0 to "100", 1000.0 to "1k", 10000.0 to "10k").forEach { (f, t) ->
            drawText(measurer, t, Offset(x(f) + 6f, size.height - 34f), labelStyle)
        }
        drawText(measurer, "+${range.toInt()}", Offset(8f, 6f), labelStyle)
        drawText(measurer, "-${range.toInt()}", Offset(8f, size.height - 34f), labelStyle)
        fun path(pts: List<FreqPoint>) = Path().apply {
            pts.forEachIndexed { i, p -> if (i == 0) moveTo(x(p.freq), y(p.gain)) else lineTo(x(p.freq), y(p.gain)) }
        }
        if (target.isNotEmpty()) drawPath(path(target), Mono.Muted, style = Stroke(3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 9f))))
        if (measurement.isNotEmpty()) drawPath(path(measurement), Mono.Faint, style = Stroke(3f))
        if (corrected.isNotEmpty()) drawPath(path(corrected), Mono.DefaultAccent.copy(alpha = 0.8f), style = Stroke(3.5f))
        drawPath(path(eq), if (enabled) Mono.Text else Mono.Faint, style = Stroke(5f))
    }
}

@Composable
private fun BandEditor(band: EqBand, onChange: (EqBand) -> Unit, onRemove: (() -> Unit)?) {
    val locale = LocalConfiguration.current.locales[0]
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(80.dp).clickable { open = !open }) {
                Text(stringResource(R.string.audio_effects_hz_value, formatHz(band.freq, locale)), style = MaterialTheme.typography.titleSmall, color = if (band.enabled) Mono.Text else Mono.Faint)
                Text(stringResource(R.string.audio_effects_band_detail, stringResource(kindLabel(band.kind)), String.format(locale, "%.2f", band.q)), style = MaterialTheme.typography.bodySmall, color = Mono.Faint)
            }
            Slider(
                value = band.gain.toFloat(),
                onValueChange = { onChange(band.copy(gain = (it * 10).roundToInt() / 10.0)) },
                valueRange = -30f..30f,
                colors = sliderColors(),
                modifier = Modifier.weight(1f),
            )
            Text(String.format(locale, "%+.1f", band.gain), style = MaterialTheme.typography.labelMedium, color = Mono.Muted, modifier = Modifier.widthIn(min = 44.dp))
        }
        if (open) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(FilterKind.PEAKING to stringResource(R.string.audio_effects_filter_peaking), FilterKind.LOWSHELF to stringResource(R.string.audio_effects_filter_low_shelf), FilterKind.HIGHSHELF to stringResource(R.string.audio_effects_filter_high_shelf)).forEach { (k, n) ->
                    Chip(n, band.kind == k) { onChange(band.copy(kind = k)) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.audio_effects_frequency), style = MaterialTheme.typography.bodySmall, color = Mono.Muted, modifier = Modifier.width(80.dp))
                Slider(
                    value = log10(band.freq).toFloat(),
                    onValueChange = { onChange(band.copy(freq = 10.0.pow(it.toDouble()).roundToInt().toDouble())) },
                    valueRange = log10(20f)..log10(20000f),
                    colors = sliderColors(),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Q", style = MaterialTheme.typography.bodySmall, color = Mono.Muted, modifier = Modifier.width(80.dp))
                Slider(
                    value = band.q.toFloat(),
                    onValueChange = { onChange(band.copy(q = (it * 100).roundToInt() / 100.0)) },
                    valueRange = 0.1f..10f,
                    colors = sliderColors(),
                )
            }
            Row {
                TextButton(onClick = { onChange(band.copy(enabled = !band.enabled)) }) {
                    Text(stringResource(if (band.enabled) R.string.audio_effects_band_disable else R.string.audio_effects_band_enable), color = Mono.Text)
                }
                Spacer(Modifier.weight(1f))
                if (onRemove != null) TextButton(onClick = onRemove) { Text(stringResource(R.string.action_remove), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun presetName(id: String, fallback: String): String = when (id) {
    "flat" -> stringResource(R.string.audio_effects_preset_flat)
    "bass_boost" -> stringResource(R.string.audio_effects_preset_bass_boost)
    "bass_reducer" -> stringResource(R.string.audio_effects_preset_bass_reducer)
    "treble_boost" -> stringResource(R.string.audio_effects_preset_treble_boost)
    "treble_reducer" -> stringResource(R.string.audio_effects_preset_treble_reducer)
    "vocal_boost" -> stringResource(R.string.audio_effects_preset_vocal_boost)
    "loudness" -> stringResource(R.string.audio_effects_preset_loudness)
    "rock" -> stringResource(R.string.audio_effects_preset_rock)
    "pop" -> stringResource(R.string.audio_effects_preset_pop)
    "classical" -> stringResource(R.string.audio_effects_preset_classical)
    "jazz" -> stringResource(R.string.audio_effects_preset_jazz)
    "electronic" -> stringResource(R.string.audio_effects_preset_electronic)
    "hip_hop" -> stringResource(R.string.audio_effects_preset_hip_hop)
    "r_and_b" -> stringResource(R.string.audio_effects_preset_r_and_b)
    "acoustic" -> stringResource(R.string.audio_effects_preset_acoustic)
    "podcast" -> stringResource(R.string.audio_effects_preset_podcast)
    else -> fallback
}

@StringRes
private fun kindLabel(k: FilterKind) = when (k) {
    FilterKind.PEAKING -> R.string.audio_effects_filter_peaking_short
    FilterKind.LOWSHELF -> R.string.audio_effects_filter_low_shelf_short
    FilterKind.HIGHSHELF -> R.string.audio_effects_filter_high_shelf_short
}

@Composable
fun AudioEffectsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val fx = remember { AudioEffects.get(context) }
    val s by fx.settings.collectAsStateWithLifecycle()
    val profiles by fx.profiles.collectAsStateWithLifecycle()
    val curves by fx.curves.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(false) }
    var profileName by remember { mutableStateOf("") }
    val eq = remember(s.bands) { fx.engine.response(s.bands, AudioEffects.POINTS) }
    val hasMeasurement = s.headphone != null && curves.measurement.isNotEmpty()
    val corrected = if (hasMeasurement) curves.measurement.zip(eq) { m, e -> FreqPoint(m.freq, m.gain + if (s.eqEnabled) e.gain else 0.0) } else emptyList()

    DisposableEffect(Unit) { onDispose { fx.flush() } }

    GlassPage(stringResource(R.string.audio_effects_title), onBack = onBack) {
        Column(Modifier.fillMaxSize().background(Mono.Black).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            GlassTop()
            FxGroup(stringResource(R.string.audio_effects_equalizer))
            FxSwitch(stringResource(R.string.audio_effects_equalizer), stringResource(R.string.audio_effects_equalizer_detail), s.eqEnabled) { v -> fx.edit { it.copy(eqEnabled = v) } }
            Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                EqGraph(eq, if (hasMeasurement) curves.measurement else emptyList(), if (hasMeasurement) curves.target else emptyList(), corrected, s.eqEnabled)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fx.presets.forEach { p -> Chip(presetName(p.id, p.name), s.preset == p.id) { fx.perform { it.applyPreset(p.id) } } }
            }
            FxSwitch(stringResource(R.string.audio_effects_auto_preamp_title), stringResource(R.string.audio_effects_auto_preamp_detail), s.autoPreamp) { v -> fx.edit { it.copy(autoPreamp = v) } }
            FxSlider(stringResource(R.string.audio_effects_preamp), s.preamp, -20f..20f, formatDb(s.preamp)) { v -> fx.edit { it.copy(preamp = (v * 10).roundToInt() / 10.0, autoPreamp = false) } }
            Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.audio_effects_bands), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { fx.perform { it.setBandCount((s.bands.size - 1).coerceAtLeast(3).toUInt()) } }) { Icon(Icons.Rounded.Remove, stringResource(R.string.audio_effects_fewer_bands), tint = Mono.Text) }
                Text(NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(s.bands.size), style = MaterialTheme.typography.titleSmall)
                IconButton(onClick = { fx.perform { it.setBandCount((s.bands.size + 1).coerceAtMost(32).toUInt()) } }) { Icon(Icons.Rounded.Add, stringResource(R.string.audio_effects_more_bands), tint = Mono.Text) }
            }
            s.bands.forEachIndexed { i, b ->
                BandEditor(
                    b,
                    onChange = { nb -> fx.edit { cur -> if (i < cur.bands.size) cur.copy(bands = cur.bands.toMutableList().also { it[i] = nb }, preset = null) else cur } },
                    onRemove = if (s.bands.size > 3) ({ fx.edit { cur -> if (i < cur.bands.size) cur.copy(bands = cur.bands.filterIndexed { j, _ -> j != i }, preset = null) else cur } }) else null,
                )
            }
            Row(Modifier.padding(horizontal = 12.dp)) {
                if (s.bands.size < 32) {
                    TextButton(onClick = {
                        fx.edit { cur -> cur.copy(bands = (cur.bands + EqBand(1000.0, 0.0, 1.0, FilterKind.PEAKING, true)).sortedBy { it.freq }, preset = null) }
                    }) { Text(stringResource(R.string.audio_effects_add_band), color = Mono.Text) }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { fx.perform { it.reset() } }) { Text(stringResource(R.string.action_reset), color = Mono.Muted) }
            }
            FxDivider()
            FxGroup(stringResource(R.string.audio_effects_saved_profiles))
            profiles.forEach { p ->
                Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { fx.perform { it.applyProfile(p.id) } }.padding(vertical = 6.dp)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        Text(pluralStringResource(R.plurals.audio_effects_profile_detail, p.bands.size, p.bands.size, formatDb(p.preamp)), style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
                    }
                    IconButton(onClick = { fx.setProfiles(fx.engine.deleteProfile(p.id)) }) { Icon(Icons.Rounded.Delete, stringResource(R.string.action_delete), tint = Mono.Muted) }
                }
            }
            TextButton(onClick = { profileName = ""; naming = true }, modifier = Modifier.padding(horizontal = 12.dp)) { Text(stringResource(R.string.audio_effects_save_profile_button), color = Mono.Text) }
            FxDivider()
            AutoEqSection(fx, s)
            FxDivider()
            FxGroup(stringResource(R.string.audio_effects_channels))
            FxSwitch(stringResource(R.string.audio_effects_mono_title), stringResource(R.string.audio_effects_mono_detail), s.mono) { v -> fx.edit { it.copy(mono = v) } }
            FxDivider()
            FxGroup(stringResource(R.string.audio_effects_spatial))
            FxSwitch(stringResource(R.string.audio_effects_spatial_title), stringResource(R.string.audio_effects_spatial_detail), s.spatialEnabled) { v -> fx.edit { it.copy(spatialEnabled = v) } }
            if (s.spatialEnabled) {
                FxSwitch(stringResource(R.string.audio_effects_crossfeed_title), stringResource(R.string.audio_effects_crossfeed_detail), s.crossfeedEnabled) { v -> fx.edit { it.copy(crossfeedEnabled = v) } }
                if (s.crossfeedEnabled) {
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(CrossfeedLevel.LOW to stringResource(R.string.audio_effects_crossfeed_low), CrossfeedLevel.MEDIUM to stringResource(R.string.audio_effects_crossfeed_medium), CrossfeedLevel.HIGH to stringResource(R.string.audio_effects_crossfeed_high)).forEach { (l, n) ->
                            Chip(n, s.crossfeedLevel == l) { fx.edit { it.copy(crossfeedLevel = l) } }
                        }
                    }
                }
                FxSwitch(stringResource(R.string.audio_effects_width_title), stringResource(R.string.audio_effects_width_detail), s.widthEnabled) { v -> fx.edit { it.copy(widthEnabled = v) } }
                if (s.widthEnabled) {
                    FxSlider(stringResource(R.string.audio_effects_width_amount), s.width, 0f..2f, String.format(LocalConfiguration.current.locales[0], "%.2f", s.width)) { v -> fx.edit { it.copy(width = (v * 20).roundToInt() / 20.0) } }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (naming) {
        AlertDialog(
            onDismissRequest = { naming = false },
            containerColor = Mono.Raised,
            titleContentColor = Mono.Text,
            title = { Text(stringResource(R.string.audio_effects_save_profile_title)) },
            text = { MonoTextField(profileName, { profileName = it }, stringResource(R.string.audio_effects_profile_name)) },
            confirmButton = {
                TextButton(onClick = {
                    naming = false
                    fx.flush()
                    fx.setProfiles(fx.engine.saveProfile(profileName))
                }) { Text(stringResource(R.string.action_save), color = Mono.Text) }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text(stringResource(R.string.action_cancel), color = Mono.Muted) } },
        )
    }
}

@Composable
private fun AutoEqSection(fx: AudioEffects, s: DspSettings) {
    val scope = rememberCoroutineScope()
    val res = LocalResources.current
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("all") }
    var results by remember { mutableStateOf<List<HeadphoneEntry>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(query, kind) {
        if (query.isNotEmpty()) delay(300)
        results = if (query.isBlank() && kind == "all") fx.engine.popularHeadphones()
        else fx.engine.searchHeadphones(query, if (kind == "all") null else kind, 100u)
    }

    fun run(entry: HeadphoneEntry) {
        busy = true
        status = res.getString(R.string.audio_effects_autoeq_loading, entry.name)
        scope.launch {
            fx.flush()
            status = try {
                val r = fx.engine.applyAutoeq(entry)
                fx.apply(r.settings)
                if (r.applied > 0u) res.getQuantityString(R.plurals.audio_effects_autoeq_applied, r.applied.toInt(), r.applied.toInt(), entry.name) else res.getString(R.string.audio_effects_autoeq_no_correction)
            } catch (e: Exception) {
                res.getString(R.string.audio_effects_autoeq_failed, entry.name)
            }
            busy = false
        }
    }

    FxGroup(stringResource(R.string.audio_effects_autoeq))
    Text(
        stringResource(R.string.audio_effects_autoeq_detail),
        style = MaterialTheme.typography.bodyMedium,
        color = Mono.Muted,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
    )
    val h = s.headphone
    if (h != null) {
        Row(Modifier.padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(h.name, style = MaterialTheme.typography.titleSmall)
                Text(status ?: stringResource(if (h.kind == "in-ear") R.string.audio_effects_in_ear else R.string.audio_effects_over_ear), style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
            }
            TextButton(onClick = { run(h) }, enabled = !busy) { Text(stringResource(R.string.audio_effects_reapply), color = Mono.Text) }
        }
    } else {
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Mono.Muted, modifier = Modifier.padding(horizontal = 20.dp)) }
    }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FxMenu(stringResource(R.string.audio_effects_target), fx.targets.map { it.id to it.label }, s.autoeqTarget, Modifier.weight(1f)) { v -> fx.edit { it.copy(autoeqTarget = v) }; fx.flush() }
            FxMenu(stringResource(R.string.audio_effects_filter_bands), listOf(5u, 10u, 15u, 20u, 32u).map { it to "$it" }, s.autoeqBands, Modifier.weight(1f)) { v -> fx.edit { it.copy(autoeqBands = v) }; fx.flush() }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FxMenu(stringResource(R.string.audio_effects_max_hz), listOf(6000u, 8000u, 10000u, 16000u, 20000u, 22000u).map { it to "${it / 1000u}k" }, s.autoeqMaxFreq, Modifier.weight(1f)) { v -> fx.edit { it.copy(autoeqMaxFreq = v) }; fx.flush() }
            FxMenu(stringResource(R.string.audio_effects_sample_rate), listOf(44100u to "44.1k", 48000u to "48k", 96000u to "96k"), s.autoeqSampleRate, Modifier.weight(1f)) { v -> fx.edit { it.copy(autoeqSampleRate = v) }; fx.flush() }
        }
    }
    Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Search, null, tint = Mono.Faint, modifier = Modifier.padding(end = 8.dp))
        MonoTextField(query, { query = it }, stringResource(R.string.audio_effects_search_headphones), Modifier.weight(1f))
    }
    Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf("all" to stringResource(R.string.audio_effects_kind_all), "over-ear" to stringResource(R.string.audio_effects_over_ear), "in-ear" to stringResource(R.string.audio_effects_in_ear)).forEach { (k, n) -> Chip(n, kind == k) { kind = k } }
        Spacer(Modifier.weight(1f))
        if (busy) CircularProgressIndicator(color = Mono.Muted, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
    }
    if (query.isEmpty() && kind == "all") {
        Text(stringResource(R.string.audio_effects_popular).uppercase(LocalConfiguration.current.locales[0]), style = MaterialTheme.typography.labelSmall, color = Mono.Faint, modifier = Modifier.padding(horizontal = 20.dp))
    }
    results.take(30).forEach { e ->
        Row(
            Modifier.fillMaxWidth().clickable(enabled = !busy) { run(e) }.padding(horizontal = 20.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                Text(stringResource(if (e.kind == "in-ear") R.string.audio_effects_in_ear else R.string.audio_effects_over_ear), style = MaterialTheme.typography.bodySmall, color = Mono.Faint)
            }
            if (s.headphone == e) Icon(Icons.Rounded.Check, null, tint = Mono.Text)
        }
    }
}
