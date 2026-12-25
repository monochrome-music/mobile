package st.monochrome.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.delay
import st.monochrome.app.R
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.ui.components.PillButton
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Appearance
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.ThemeColors
import st.monochrome.core.ThemeSpec
import st.monochrome.core.themeDefault
import st.monochrome.core.themePresets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.selected
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import st.monochrome.app.ui.components.ConfirmDialog
import st.monochrome.core.CommunityTheme
import java.text.NumberFormat
import kotlin.math.roundToInt

private val presets: List<ThemeSpec> by lazy { themePresets() }

private val HEX = Regex("^#?[0-9a-fA-F]{6}$")

private fun hexColor(hex: String): Color = runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Color.Gray)

private fun Color.hex() = "#%06x".format(toArgb() and 0xFFFFFF)

private fun edit(f: (ThemeSpec) -> ThemeSpec) {
    Appearance.custom?.let { Appearance.editCustom(f(it)) }
}

private fun step(v: Float, by: Float) = (v / by).roundToInt() * by

@Composable
fun CustomThemeGallery() {
    val active = Appearance.spec
    val items = presets + listOf(Appearance.custom?.takeIf { c -> presets.none { it == c } } ?: themeDefault())
    Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.theme_gallery_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items.forEach { t -> SpecChip(t, active != null && active == t) { Appearance.applyCustom(t) } }
        }
    }
}

@Composable
private fun SpecChip(spec: ThemeSpec, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.clip(shape).background(if (selected) Mono.Text else Mono.Elevated).clickable(onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            spec.name,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) Mono.Black else Mono.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (spec.author.isNotBlank()) Text(
            stringResource(R.string.theme_by_author, spec.author),
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) Mono.Black.copy(alpha = 0.7f) else Mono.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun MyThemes() {
    val active = Appearance.spec
    Column(Modifier.fillMaxWidth()) {
        if (Appearance.saved.isEmpty()) EmptyLine(stringResource(R.string.theme_my_empty))
        Appearance.saved.forEach { t ->
            ThemeRow(t.name, t.author.takeIf { it.isNotBlank() }?.let { stringResource(R.string.theme_by_author, it) }, active == t, { Appearance.applyCustom(t) }) {
                IconButton(onClick = { Appearance.deleteTheme(t) }) {
                    Icon(Icons.Rounded.Delete, stringResource(R.string.action_delete), tint = Mono.Muted)
                }
            }
        }
    }
}

@Composable
private fun ThemeRow(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).semantics { this.selected = selected }
            .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Mono.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(Icons.Rounded.Check, null, tint = Mono.Text, modifier = Modifier.padding(horizontal = 8.dp).size(20.dp))
        trailing()
    }
}

@Composable
private fun EmptyLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
}

object Community {
    var revision by mutableIntStateOf(0)
        private set
    private val counted = mutableSetOf<String>()

    fun changed() {
        revision++
    }

    fun countOnce(id: String): Boolean = counted.add(id)
}

private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

@Composable
private fun communitySubtitle(t: CommunityTheme): String {
    val count = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(t.installs.toLong())
    val installs = pluralStringResource(R.plurals.theme_installs, t.installs.coerceAtMost(Int.MAX_VALUE.toULong()).toInt(), count)
    return if (t.author.isBlank()) installs else stringResource(R.string.theme_by_author, t.author) + " · " + installs
}

@Composable
fun CommunityThemes() {
    val mono = LocalMono.current
    val scope = rememberCoroutineScope()
    val account = mono.container.account
    var query by rememberSaveable { mutableStateOf("") }
    var popular by rememberSaveable { mutableStateOf(true) }
    var items by remember { mutableStateOf<List<CommunityTheme>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var more by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val active = Appearance.spec
    LaunchedEffect(query, popular, retry, Community.revision) {
        if (query.isNotBlank()) delay(350)
        loading = true
        error = null
        attempt { account.communityThemes(query, popular, 1) }
            .onSuccess { r ->
                items = r.items
                page = r.page.toInt()
                more = r.more
            }
            .onFailure { e ->
                items = emptyList()
                more = false
                error = e.message?.let(mono::core) ?: mono.str(R.string.theme_community_error)
            }
        loading = false
    }
    Column(Modifier.fillMaxWidth()) {
        MonoTextField(
            value = query,
            onValueChange = { query = it.take(60) },
            label = stringResource(R.string.theme_community_search),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        )
        Row(Modifier.padding(horizontal = 20.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SortChip(stringResource(R.string.theme_community_popular), popular) { popular = true }
            SortChip(stringResource(R.string.theme_community_newest), !popular) { popular = false }
        }
        when {
            loading && items.isEmpty() -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Mono.Muted, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
            }
            error != null -> Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.theme_community_error), style = MaterialTheme.typography.bodyMedium)
                    Text(error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = Mono.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { retry++ }) { Text(stringResource(R.string.action_retry), color = Mono.Text) }
            }
            items.isEmpty() -> EmptyLine(stringResource(R.string.theme_community_empty))
        }
        items.forEach { t ->
            ThemeRow(t.name, communitySubtitle(t), active != null && active == t.spec, {
                Appearance.applyCustom(t.spec)
                mono.toast(mono.str(R.string.theme_applied, t.name))
                if (Community.countOnce(t.id)) scope.launch { attempt { account.countThemeInstall(t.id) } }
            })
        }
        if (more && error == null) {
            Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                if (loadingMore) {
                    CircularProgressIndicator(color = Mono.Muted, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                } else {
                    PillButton(stringResource(R.string.theme_community_more)) {
                        loadingMore = true
                        scope.launch {
                            attempt { account.communityThemes(query, popular, page + 1) }
                                .onSuccess { r ->
                                    val seen = items.map { it.id }.toSet()
                                    items = items + r.items.filter { it.id !in seen }
                                    page = r.page.toInt()
                                    more = r.more
                                }
                                .onFailure { e -> mono.toast(e.message?.let(mono::core) ?: mono.str(R.string.theme_community_error)) }
                            loadingMore = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SortChip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = if (on) Mono.Black else Mono.Text,
        modifier = Modifier.clip(CircleShape).background(if (on) Mono.Text else Mono.Elevated)
            .clickable(onClick = onClick).semantics { selected = on }.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
fun PublishedThemes() {
    val mono = LocalMono.current
    val scope = rememberCoroutineScope()
    val account = mono.container.account
    var items by remember { mutableStateOf<List<CommunityTheme>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<CommunityTheme?>(null) }
    val active = Appearance.spec
    LaunchedEffect(retry, Community.revision) {
        error = null
        val all = mutableListOf<CommunityTheme>()
        var page = 1
        attempt {
            while (true) {
                val r = account.communityThemes("", false, page, mine = true)
                all += r.items
                if (!r.more || page >= 10) break
                page++
            }
        }.onSuccess { items = all }
            .onFailure { e -> error = e.message?.let(mono::core) ?: mono.str(R.string.theme_community_error) }
    }
    Column(Modifier.fillMaxWidth()) {
        val list = items
        when {
            error != null -> Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { retry++ }) { Text(stringResource(R.string.action_retry), color = Mono.Text) }
            }
            list == null -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Mono.Muted, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
            }
            list.isEmpty() -> EmptyLine(stringResource(R.string.theme_published_empty))
            else -> list.forEach { t ->
                ThemeRow(t.name, communitySubtitle(t), active != null && active == t.spec, { Appearance.applyCustom(t.spec) }) {
                    IconButton(onClick = { removing = t }) {
                        Icon(Icons.Rounded.Delete, stringResource(R.string.theme_unpublish), tint = Mono.Muted)
                    }
                }
            }
        }
    }
    removing?.let { t ->
        ConfirmDialog(
            title = stringResource(R.string.theme_unpublish_title, t.name),
            body = stringResource(R.string.theme_unpublish_body),
            confirm = stringResource(R.string.theme_unpublish),
            destructive = true,
            onConfirm = {
                removing = null
                scope.launch {
                    attempt { account.unpublishTheme(t.id) }
                        .onSuccess {
                            mono.toast(mono.str(R.string.theme_unpublished, t.name))
                            Community.changed()
                        }
                        .onFailure { e -> mono.toast(e.message?.let(mono::core) ?: mono.str(R.string.error_generic)) }
                }
            },
            onDismiss = { removing = null },
        )
    }
}

@Composable
private fun PublishButton() {
    val mono = LocalMono.current
    val scope = rememberCoroutineScope()
    val user by mono.container.account.user.collectAsStateWithLifecycle()
    var confirming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    if (user == null) {
        PillButton(stringResource(R.string.theme_publish_sign_in)) { mono.openLogin() }
        return
    }
    PillButton(stringResource(R.string.theme_publish)) { if (!busy) confirming = true }
    val spec = Appearance.custom
    if (confirming && spec != null) ConfirmDialog(
        title = stringResource(R.string.theme_publish_title, spec.name),
        body = stringResource(R.string.theme_publish_body),
        confirm = stringResource(R.string.theme_publish),
        onConfirm = {
            confirming = false
            busy = true
            scope.launch {
                attempt { mono.container.account.publishTheme(spec) }
                    .onSuccess {
                        mono.toast(mono.str(R.string.theme_published, spec.name))
                        Community.changed()
                    }
                    .onFailure { e -> mono.toast(e.message?.let(mono::core) ?: mono.str(R.string.error_generic)) }
                busy = false
            }
        },
        onDismiss = { confirming = false },
    )
}

@Composable
fun ThemeEditor() {
    key(Appearance.customRevision) { EditorBody() }
}

@Composable
private fun EditorBody() {
    val mono = LocalMono.current
    val spec = Appearance.custom ?: return
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CommitField(spec.name, stringResource(R.string.theme_name)) { v -> if (v.isNotBlank()) edit { it.copy(name = v) } }
            CommitField(spec.author, stringResource(R.string.theme_author)) { v -> edit { it.copy(author = v) } }
        }
        ChoiceRow(
            stringResource(R.string.theme_scheme),
            listOf("dark" to stringResource(R.string.theme_scheme_dark), "light" to stringResource(R.string.theme_scheme_light)),
            spec.scheme,
        ) { v -> edit { it.copy(scheme = v) } }

        SubHeading(stringResource(R.string.theme_colors))
        val c = spec.colors
        ColorRow(stringResource(R.string.theme_color_background), c.background) { v -> editColors { it.copy(background = v) } }
        ColorRow(stringResource(R.string.theme_color_surface), c.surface) { v -> editColors { it.copy(surface = v) } }
        ColorRow(stringResource(R.string.theme_color_surface2), c.surface2) { v -> editColors { it.copy(surface2 = v) } }
        ColorRow(stringResource(R.string.theme_color_surface3), c.surface3) { v -> editColors { it.copy(surface3 = v) } }
        ColorRow(stringResource(R.string.theme_color_border), c.border) { v -> editColors { it.copy(border = v) } }
        ColorRow(stringResource(R.string.theme_color_text), c.text) { v -> editColors { it.copy(text = v) } }
        ColorRow(stringResource(R.string.theme_color_muted), c.muted) { v -> editColors { it.copy(muted = v) } }
        ColorRow(stringResource(R.string.theme_color_accent), c.accent) { v -> editColors { it.copy(accent = v) } }
        ColorRow(stringResource(R.string.theme_color_on_accent), c.onAccent) { v -> editColors { it.copy(onAccent = v) } }
        ColorRow(stringResource(R.string.theme_color_danger), c.danger) { v -> editColors { it.copy(danger = v) } }

        SubHeading(stringResource(R.string.theme_fonts))
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FontField(spec.fonts.body, stringResource(R.string.theme_font_body)) { v -> edit { it.copy(fonts = it.fonts.copy(body = v)) } }
            FontField(spec.fonts.display, stringResource(R.string.theme_font_display)) { v -> edit { it.copy(fonts = it.fonts.copy(display = v)) } }
            Text(stringResource(R.string.theme_font_hint), style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
        }

        SubHeading(stringResource(R.string.theme_scale))
        ScaleSlider(stringResource(R.string.theme_scale_text), spec.scale.text, 0.8f..1.4f, 0.05f) { v -> edit { it.copy(scale = it.scale.copy(text = v)) } }
        ScaleSlider(stringResource(R.string.theme_scale_radius), spec.scale.radius, 0f..2.5f, 0.1f) { v -> edit { it.copy(scale = it.scale.copy(radius = v)) } }
        ScaleSlider(stringResource(R.string.theme_scale_density), spec.scale.density, 0.7f..1.4f, 0.05f) { v -> edit { it.copy(scale = it.scale.copy(density = v)) } }
        ScaleSlider(stringResource(R.string.theme_scale_weight), spec.scale.weight, 0.8f..1.3f, 0.05f) { v -> edit { it.copy(scale = it.scale.copy(weight = v)) } }
        ScaleSlider(stringResource(R.string.theme_glow), spec.effects.glow, 0f..1f, 0.05f) { v -> edit { it.copy(effects = it.effects.copy(glow = v)) } }

        SubHeading(stringResource(R.string.theme_layout))
        ChoiceRow(
            stringResource(R.string.theme_covers),
            listOf(
                "rounded" to stringResource(R.string.theme_covers_rounded),
                "square" to stringResource(R.string.theme_covers_square),
                "circle" to stringResource(R.string.theme_covers_circle),
            ),
            spec.layout.covers,
        ) { v -> edit { it.copy(layout = it.layout.copy(covers = v)) } }
        ChoiceRow(
            stringResource(R.string.theme_cards),
            listOf(
                "small" to stringResource(R.string.theme_cards_small),
                "medium" to stringResource(R.string.theme_cards_medium),
                "large" to stringResource(R.string.theme_cards_large),
            ),
            spec.layout.cards,
        ) { v -> edit { it.copy(layout = it.layout.copy(cards = v)) } }
        ChoiceRow(
            stringResource(R.string.theme_player),
            listOf(
                "floating" to stringResource(R.string.theme_player_floating),
                "docked" to stringResource(R.string.theme_player_docked),
                "minimal" to stringResource(R.string.theme_player_minimal),
            ),
            spec.layout.player,
        ) { v -> edit { it.copy(layout = it.layout.copy(player = v)) } }
        ChoiceRow(
            stringResource(R.string.theme_headings),
            listOf(
                "normal" to stringResource(R.string.theme_headings_normal),
                "upper" to stringResource(R.string.theme_headings_upper),
                "lower" to stringResource(R.string.theme_headings_lower),
            ),
            spec.layout.headings,
        ) { v -> edit { it.copy(layout = it.layout.copy(headings = v)) } }

        SubHeading(stringResource(R.string.theme_effects))
        SwitchRow(stringResource(R.string.theme_blur), spec.effects.blur) { v -> edit { it.copy(effects = it.effects.copy(blur = v)) } }
        SwitchRow(stringResource(R.string.theme_glass), spec.effects.glass) { v -> edit { it.copy(effects = it.effects.copy(glass = v)) } }
        SwitchRow(stringResource(R.string.theme_shadows), spec.effects.shadows) { v -> edit { it.copy(effects = it.effects.copy(shadows = v)) } }
        SwitchRow(stringResource(R.string.theme_borders), spec.effects.borders) { v -> edit { it.copy(effects = it.effects.copy(borders = v)) } }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PillButton(stringResource(R.string.theme_save), filled = true) {
                Appearance.custom?.let {
                    Appearance.saveTheme(it)
                    mono.toast(mono.str(R.string.theme_saved, it.name))
                }
            }
            PillButton(stringResource(R.string.action_reset)) { Appearance.applyCustom(themeDefault()) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PublishButton()
        }
    }
}

private fun editColors(f: (ThemeColors) -> ThemeColors) = edit { it.copy(colors = f(it.colors)) }

@Composable
private fun SubHeading(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = Mono.Muted,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 6.dp),
    )
}

@Composable
private fun CommitField(initial: String, label: String, onCommit: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    MonoTextField(
        value = text,
        onValueChange = {
            text = it.take(40)
            onCommit(text)
        },
        label = label,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun FontField(initial: String, label: String, onCommit: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    var dirty by remember { mutableStateOf(false) }
    LaunchedEffect(text) {
        if (!dirty) return@LaunchedEffect
        delay(900)
        onCommit(text.trim())
    }
    MonoTextField(
        value = text,
        onValueChange = {
            text = it.take(48)
            dirty = true
        },
        label = label,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ColorRow(label: String, value: String, onChange: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    var picking by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(hexColor(value)).border(1.dp, Mono.Line, CircleShape)
                .clickable { picking = true }
                .semantics { contentDescription = label },
        )
        Spacer(Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        MonoTextField(
            value = text,
            onValueChange = {
                text = it.take(7)
                if (HEX.matches(text)) onChange("#" + text.removePrefix("#").lowercase())
            },
            label = stringResource(R.string.theme_hex),
            isError = text.isNotEmpty() && !HEX.matches(text),
            modifier = Modifier.width(132.dp),
        )
    }
    if (picking) ColorPicker(label, hexColor(value), onDismiss = { picking = false }) {
        picking = false
        onChange(it.hex())
    }
}

@Composable
private fun ColorPicker(title: String, initial: Color, onDismiss: () -> Unit, onPick: (Color) -> Unit) {
    val start = remember { FloatArray(3).also { ColorUtils.colorToHSL(initial.toArgb(), it) } }
    var h by remember { mutableFloatStateOf(start[0]) }
    var s by remember { mutableFloatStateOf(start[1]) }
    var l by remember { mutableFloatStateOf(start[2]) }
    val color = Color(ColorUtils.HSLToColor(floatArrayOf(h, s, l)))
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Mono.Raised,
        titleContentColor = Mono.Text,
        textContentColor = Mono.Muted,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp)).background(color).border(1.dp, Mono.Line, RoundedCornerShape(10.dp)))
                Text(color.hex(), style = MaterialTheme.typography.labelLarge, color = Mono.Text, modifier = Modifier.padding(top = 4.dp))
                PickerSlider(stringResource(R.string.theme_hue), h, 0f..360f) { h = it }
                PickerSlider(stringResource(R.string.theme_saturation), s, 0f..1f) { s = it }
                PickerSlider(stringResource(R.string.theme_lightness), l, 0f..1f) { l = it }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(color) }) { Text(stringResource(R.string.action_save), color = Mono.Text) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = Mono.Muted) } },
    )
}

@Composable
private fun PickerSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Mono.Muted)
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = sliderColors(),
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

@Composable
private fun sliderColors() = SliderDefaults.colors(
    thumbColor = Mono.Text,
    activeTrackColor = Mono.Text,
    inactiveTrackColor = Mono.Line,
    activeTickColor = Color.Transparent,
    inactiveTickColor = Color.Transparent,
)

@Composable
private fun ScaleSlider(label: String, value: Double, range: ClosedFloatingPointRange<Float>, by: Float, onChange: (Double) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text("%.2f".format(value), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { v ->
                val next = (step(v, by) * 100).roundToInt() / 100.0
                if (next != value) onChange(next)
            },
            valueRange = range,
            colors = sliderColors(),
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

@Composable
private fun ChoiceRow(title: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (id, label) ->
                val on = id == selected
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (on) Mono.Black else Mono.Text,
                    modifier = Modifier.clip(CircleShape).background(if (on) Mono.Text else Mono.Elevated)
                        .clickable { onSelect(id) }.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, colors = monoSwitchColors())
    }
}
