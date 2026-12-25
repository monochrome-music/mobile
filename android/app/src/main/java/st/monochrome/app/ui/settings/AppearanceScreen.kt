package st.monochrome.app.ui.settings

import st.monochrome.app.ui.components.GlassPage
import st.monochrome.app.ui.components.GlassTop
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.core.graphics.ColorUtils
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Appearance
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.MonoStyle
import st.monochrome.app.ui.theme.color
import st.monochrome.core.ThemeOption
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import java.text.NumberFormat
import st.monochrome.app.R

@Composable
fun AppearanceScreen(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    GlassPage(stringResource(R.string.settings_appearance_title)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(contentPadding)) {
            GlassTop()
            Heading(stringResource(R.string.appearance_group_theme))
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Appearance.themes.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { t -> ThemeTile(t, t.id == Appearance.theme, Modifier.weight(1f)) { Appearance.updateTheme(t.id) } }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            CustomThemeGallery()
            Line()
            Heading(stringResource(R.string.appearance_group_community))
            CommunityThemes()
            Line()
            Heading(stringResource(R.string.appearance_group_my_themes))
            MyThemes()
            val user by mono.container.account.user.collectAsStateWithLifecycle()
            if (user != null) {
                Line()
                Heading(stringResource(R.string.appearance_group_published))
                PublishedThemes()
            }
            val custom = Appearance.spec != null
            if (custom) {
                Line()
                Heading(stringResource(R.string.appearance_group_editor))
                ThemeEditor()
            }
            Line()
            Heading(stringResource(R.string.appearance_group_colors))
            if (custom) {
                Text(
                    stringResource(R.string.theme_colors_managed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Mono.Muted,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
            } else {
                Toggle(stringResource(R.string.appearance_dynamic_colors_title), stringResource(R.string.appearance_dynamic_colors_detail), Appearance.dynamicColors, Appearance::updateDynamicColors)
                AccentPicker()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Line()
                Heading(stringResource(R.string.appearance_group_effects))
                Toggle(
                    stringResource(R.string.appearance_glass_title),
                    stringResource(if (Appearance.liquidGlass && !MonoStyle.themeGlass) R.string.appearance_glass_detail_theme else R.string.appearance_glass_detail),
                    Appearance.liquidGlass,
                    Appearance::updateLiquidGlass,
                )
            }
            Line()
            Heading(stringResource(R.string.appearance_group_text))
            val percent = (Appearance.fontScale * 100).roundToInt()
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.appearance_font_size), style = MaterialTheme.typography.titleMedium)
                    Text(NumberFormat.getPercentInstance(LocalConfiguration.current.locales[0]).format(percent / 100.0), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
                if (percent != 100) TextButton(onClick = { Appearance.updateFontScale(1f) }) { Text(stringResource(R.string.action_reset), color = Mono.Muted) }
            }
            Slider(
                value = Appearance.fontScale,
                onValueChange = { Appearance.updateFontScale((it * 20).roundToInt() / 20f) },
                valueRange = Appearance.FONT_SCALES,
                steps = 8,
                colors = SliderDefaults.colors(thumbColor = Mono.Text, activeTrackColor = Mono.Text, inactiveTrackColor = Mono.Line, activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            if (!custom) {
                Line()
                Heading(stringResource(R.string.appearance_group_player))
                Toggle(stringResource(R.string.appearance_square_cover_title), stringResource(R.string.appearance_square_cover_detail), Appearance.squareCover, Appearance::updateSquareCover)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun hueColor(hue: Float) = Color(ColorUtils.HSLToColor(floatArrayOf(hue, 0.75f, 0.55f)))

private fun Color.hex() = "#%06x".format(toArgb() and 0xFFFFFF)

@Composable
private fun AccentPicker() {
    val current = Appearance.accent
    val custom = current.startsWith("#")
    var open by remember { mutableStateOf(custom) }
    var hue by remember {
        val hsl = FloatArray(3)
        if (custom) ColorUtils.colorToHSL(Appearance.colors.accent.toArgb(), hsl)
        mutableFloatStateOf(if (custom) hsl[0] else 0f)
    }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text(stringResource(R.string.appearance_accent_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(if (Appearance.dynamicColors) R.string.appearance_accent_detail_dynamic else R.string.appearance_accent_detail),
                style = MaterialTheme.typography.bodyMedium,
                color = Mono.Muted,
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Swatch(Brush.linearGradient(listOf(Appearance.themeAccent(), Appearance.themeAccent())), current.isEmpty(), stringResource(R.string.appearance_accent_theme_default), slashed = true) {
                open = false
                Appearance.updateAccent("")
            }
            Appearance.accents.forEach { a ->
                val c = a.color.color()
                Swatch(Brush.linearGradient(listOf(c, c)), current == a.id, accentName(a.id, a.name)) {
                    open = false
                    Appearance.updateAccent(a.id)
                }
            }
            Swatch(Brush.sweepGradient((0..6).map { hueColor(it * 60f) }), custom, stringResource(R.string.appearance_accent_custom)) {
                open = true
                Appearance.updateAccent(hueColor(hue).hex())
            }
        }
        if (open) {
            val hueLabel = stringResource(R.string.appearance_accent_hue)
            Box(Modifier.padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(10.dp).clip(CircleShape).background(Brush.horizontalGradient((0..6).map { hueColor(it * 60f) })))
                Slider(
                    value = hue,
                    onValueChange = { hue = it },
                    onValueChangeFinished = { Appearance.updateAccent(hueColor(hue).hex()) },
                    valueRange = 0f..359f,
                    colors = SliderDefaults.colors(thumbColor = hueColor(hue), activeTrackColor = Color.Transparent, inactiveTrackColor = Color.Transparent, activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
                    modifier = Modifier.semantics { contentDescription = hueLabel },
                )
            }
        }
    }
}

@Composable
private fun Swatch(fill: Brush, selected: Boolean, label: String, slashed: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(42.dp).clip(CircleShape)
            .border(2.dp, if (selected) Mono.Text else Color.Transparent, CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label; this.selected = selected }
            .padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(fill).border(1.dp, Mono.Line, CircleShape))
        if (slashed) Box(Modifier.width(2.dp).height(30.dp).graphicsLayer { rotationZ = 45f }.background(Mono.Black.copy(alpha = 0.8f)))
    }
}

@Composable
private fun ThemeTile(theme: ThemeOption, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val swatch = theme.swatch.map { it.color() }
    val bg = swatch.getOrElse(0) { Color.Black }
    val fg = swatch.getOrElse(1) { Color.White }
    val highlight = swatch.getOrElse(2) { fg }
    val shape = RoundedCornerShape(12.dp)
    Column(modifier.clip(shape).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.3f).clip(shape)
                .border(if (selected) 2.dp else 1.dp, if (selected) Mono.Text else Mono.Line, shape),
        ) {
            if (theme.id == "system") {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxSize().background(Color.Black))
                    Box(Modifier.weight(1f).fillMaxSize().background(Color.White))
                }
            } else {
                Column(Modifier.fillMaxSize().background(bg).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(14.dp).clip(CircleShape).background(highlight))
                    Box(Modifier.fillMaxWidth(0.8f).height(5.dp).clip(CircleShape).background(fg))
                    Box(Modifier.fillMaxWidth(0.5f).height(5.dp).clip(CircleShape).background(fg.copy(alpha = 0.5f)))
                }
            }
        }
        Text(
            themeName(theme.id, theme.name),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) Mono.Text else Mono.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }
}

@Composable
private fun Toggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, colors = monoSwitchColors())
    }
}

@Composable
private fun Heading(title: String) {
    Text(
        title.uppercase(LocalConfiguration.current.locales[0]),
        style = MaterialTheme.typography.labelSmall,
        color = Mono.Muted,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun themeName(id: String, fallback: String): String = when (id) {
    "system" -> stringResource(R.string.appearance_theme_system)
    "monochrome" -> stringResource(R.string.appearance_theme_black)
    "dark" -> stringResource(R.string.appearance_theme_dark)
    "white" -> stringResource(R.string.appearance_theme_white)
    "ocean" -> stringResource(R.string.appearance_theme_ocean)
    "purple" -> stringResource(R.string.appearance_theme_purple)
    "forest" -> stringResource(R.string.appearance_theme_forest)
    else -> fallback
}

@Composable
private fun accentName(id: String, fallback: String): String = when (id) {
    "red" -> stringResource(R.string.appearance_accent_red)
    "orange" -> stringResource(R.string.appearance_accent_orange)
    "amber" -> stringResource(R.string.appearance_accent_amber)
    "lime" -> stringResource(R.string.appearance_accent_lime)
    "green" -> stringResource(R.string.appearance_accent_green)
    "teal" -> stringResource(R.string.appearance_accent_teal)
    "sky" -> stringResource(R.string.appearance_accent_sky)
    "blue" -> stringResource(R.string.appearance_accent_blue)
    "violet" -> stringResource(R.string.appearance_accent_violet)
    "pink" -> stringResource(R.string.appearance_accent_pink)
    else -> fallback
}

@Composable
private fun Line() {
    HorizontalDivider(color = Mono.Divider, modifier = Modifier.padding(top = 12.dp))
}
