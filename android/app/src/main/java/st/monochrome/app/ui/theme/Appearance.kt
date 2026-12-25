package st.monochrome.app.ui.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import st.monochrome.app.R
import st.monochrome.core.AccentOption
import st.monochrome.core.ThemeFontsLoader
import st.monochrome.core.ThemeOption
import st.monochrome.core.ThemeSpec
import st.monochrome.core.accentOptions
import st.monochrome.core.ThemePalette
import st.monochrome.core.themeDecode
import st.monochrome.core.themeEncode
import st.monochrome.core.themeOptions
import st.monochrome.core.themePalette
import st.monochrome.core.themeSpecPalette
import st.monochrome.core.themeValidate

class MonoColors(p: ThemePalette) {
    val light = p.light
    val black = p.background.color()
    val surface = p.surface.color()
    val raised = p.raised.color()
    val elevated = p.elevated.color()
    val line = p.line.color()
    val text = p.text.color()
    val muted = p.muted.color()
    val faint = p.faint.color()
    val accent = p.accent.color()
    val onText = p.onText.color()
    val error = p.error.color()
}

fun UInt.color() = Color(0xFF000000.toInt() or toInt())

object Appearance {
    val FONT_SCALES = 0.85f..1.3f
    const val CUSTOM = "custom"
    const val DEFAULT_FONT = "Inter"
    const val MAX_SAVED = 50

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var fontLoader: ThemeFontsLoader? = null
    private var fontJob: Job? = null
    private val weights = listOf(400 to FontWeight.Normal, 500 to FontWeight.Medium, 600 to FontWeight.SemiBold, 700 to FontWeight.Bold, 800 to FontWeight.ExtraBold)
    @OptIn(ExperimentalTextApi::class)
    private val inter = FontFamily(weights.map { (w, weight) -> Font(R.font.inter, weight, variationSettings = FontVariation.Settings(FontVariation.weight(w))) })
    private val families = hashMapOf(DEFAULT_FONT to inter)

    private var prefs: SharedPreferences? = null
    val themes: List<ThemeOption> by lazy { themeOptions() }
    val accents: List<AccentOption> by lazy { accentOptions() }

    var theme by mutableStateOf("monochrome")
        private set
    var accent by mutableStateOf("")
        private set
    var dynamicColors by mutableStateOf(true)
        private set
    var fontScale by mutableFloatStateOf(1f)
        private set
    var squareCover by mutableStateOf(false)
        private set
    var liquidGlass by mutableStateOf(true)
        private set
    var systemDark by mutableStateOf(true)
        private set
    var colors by mutableStateOf(MonoColors(themePalette("monochrome", true, "")))
        private set
    var custom by mutableStateOf<ThemeSpec?>(null)
        private set
    var customRevision by mutableStateOf(0)
        private set
    var saved by mutableStateOf<List<ThemeSpec>>(emptyList())
        private set
    var bodyFont by mutableStateOf<FontFamily?>(inter)
        private set
    var displayFont by mutableStateOf<FontFamily?>(inter)
        private set

    val spec: ThemeSpec? get() = if (theme == CUSTOM) custom else null
    val dynamicActive: Boolean get() = dynamicColors && theme != CUSTOM

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        prefs = p
        theme = p.getString("theme", "monochrome") ?: "monochrome"
        accent = p.getString("accent", "") ?: ""
        dynamicColors = p.getBoolean("dynamic_colors", true)
        fontScale = p.getFloat("font_scale", 1f).coerceIn(FONT_SCALES)
        squareCover = p.getBoolean("square_cover", false)
        liquidGlass = p.getBoolean("liquid_glass", true)
        custom = p.getString("custom_theme", null)?.let { runCatching { themeDecode(it) }.getOrNull() }
        saved = p.getString("saved_themes", null).orEmpty().lines().filter { it.isNotBlank() }
            .mapNotNull { runCatching { themeDecode(it) }.getOrNull() }.take(MAX_SAVED)
        if (theme == CUSTOM && custom == null) theme = "monochrome"
        resolve()
    }

    fun attachFonts(loader: ThemeFontsLoader) {
        fontLoader = loader
        loadFonts()
    }

    fun applyCustom(input: ThemeSpec) {
        val next = themeValidate(input)
        custom = next
        customRevision++
        theme = CUSTOM
        prefs?.edit()?.putString("custom_theme", themeEncode(next))?.putString("theme", CUSTOM)?.apply()
        resolve()
    }

    fun editCustom(input: ThemeSpec) {
        val next = themeValidate(input)
        if (next == custom && theme == CUSTOM) return
        custom = next
        theme = CUSTOM
        prefs?.edit()?.putString("custom_theme", themeEncode(next))?.putString("theme", CUSTOM)?.apply()
        resolve()
    }

    fun saveTheme(input: ThemeSpec) {
        val next = themeValidate(input)
        saved = (listOf(next) + saved.filter { it.name != next.name }).take(MAX_SAVED)
        persistSaved()
    }

    fun deleteTheme(input: ThemeSpec) {
        saved = saved.filter { it.name != input.name }
        persistSaved()
    }

    private fun persistSaved() {
        prefs?.edit()?.putString("saved_themes", saved.joinToString("\n") { themeEncode(it) })?.apply()
    }

    private fun loadFonts() {
        val s = spec
        val loader = fontLoader
        fontJob?.cancel()
        val body = s?.fonts?.body.orEmpty().ifBlank { DEFAULT_FONT }
        val display = s?.fonts?.display.orEmpty().ifBlank { body }
        bodyFont = families[body]
        displayFont = families[display]
        if (loader == null || (bodyFont != null && displayFont != null)) return
        fontJob = scope.launch {
            val b = family(loader, body)
            bodyFont = b
            displayFont = if (display == body) b else family(loader, display)
        }
    }

    private suspend fun family(loader: ThemeFontsLoader, name: String): FontFamily? {
        if (name.isBlank()) return null
        families[name]?.let { return it }
        val fonts = weights.mapNotNull { (w, weight) ->
            val path = runCatching { loader.fontFile(name, w.toUInt()) }.getOrNull() ?: return@mapNotNull null
            withContext(Dispatchers.IO) { runCatching { Font(File(path), weight) }.getOrNull() }
        }
        if (fonts.isEmpty()) return null
        val f = runCatching { FontFamily(fonts) }.getOrNull() ?: return null
        families[name] = f
        return f
    }

    fun updateTheme(id: String) {
        theme = id
        prefs?.edit()?.putString("theme", id)?.apply()
        resolve()
    }

    fun updateAccent(value: String) {
        accent = value
        prefs?.edit()?.putString("accent", value)?.apply()
        if (value.isNotEmpty()) updateDynamicColors(false)
        resolve()
    }

    fun themeAccent() = spec?.let { themeSpecPalette(it).accent.color() } ?: themePalette(theme, systemDark, "").accent.color()

    fun updateDynamicColors(on: Boolean) {
        dynamicColors = on
        prefs?.edit()?.putBoolean("dynamic_colors", on)?.apply()
    }

    fun updateFontScale(scale: Float) {
        fontScale = scale.coerceIn(FONT_SCALES)
        prefs?.edit()?.putFloat("font_scale", fontScale)?.apply()
    }

    fun updateSquareCover(on: Boolean) {
        squareCover = on
        prefs?.edit()?.putBoolean("square_cover", on)?.apply()
    }

    fun updateLiquidGlass(on: Boolean) {
        liquidGlass = on
        prefs?.edit()?.putBoolean("liquid_glass", on)?.apply()
    }

    fun updateSystemDark(dark: Boolean) {
        if (dark == systemDark) return
        systemDark = dark
        if (theme == "system") resolve()
    }

    private fun resolve() {
        val s = spec
        colors = MonoColors(if (s != null) themeSpecPalette(s) else themePalette(theme, systemDark, accent))
        loadFonts()
    }
}
