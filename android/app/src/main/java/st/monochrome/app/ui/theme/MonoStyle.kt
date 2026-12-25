package st.monochrome.app.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.DefaultShadowColor
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

enum class PlayerStyle { Floating, Docked, Minimal }

object MonoStyle {
    private val s get() = Appearance.spec

    val radius: Float get() = s?.scale?.radius?.toFloat() ?: 1f
    val density: Float get() = s?.scale?.density?.toFloat() ?: 1f
    val textScale: Float get() = s?.scale?.text?.toFloat() ?: 1f
    val weight: Float get() = s?.scale?.weight?.toFloat() ?: 1f
    val cardScale: Float
        get() = when (s?.layout?.cards) {
            "small" -> 0.8f
            "large" -> 1.25f
            else -> 1f
        }
    val player: PlayerStyle
        get() = when (s?.layout?.player) {
            "docked" -> PlayerStyle.Docked
            "minimal" -> PlayerStyle.Minimal
            else -> PlayerStyle.Floating
        }
    val headings: String get() = s?.layout?.headings ?: "normal"
    val blur: Boolean get() = s?.effects?.blur ?: true
    val themeGlass: Boolean get() = s?.effects?.glass ?: true
    val glass: Boolean get() = Appearance.liquidGlass && themeGlass
    val shadows: Boolean get() = s?.effects?.shadows ?: true
    val borders: Boolean get() = s?.effects?.borders ?: true
    val glow: Float get() = s?.effects?.glow?.toFloat() ?: 0f

    fun r(base: Dp): Dp = base * radius

    fun space(base: Dp): Dp = base * density

    fun card(base: Dp): Dp = if (base == Dp.Unspecified) base else base * cardScale

    fun shape(base: Dp): Shape = RoundedCornerShape(r(base))

    fun artShape(base: Dp): Shape = when (s?.layout?.covers ?: "rounded") {
        "square" -> RectangleShape
        "circle" -> CircleShape
        else -> RoundedCornerShape(r(base))
    }

    fun playerArtRadius(base: Dp): Dp = when (s?.layout?.covers) {
        null -> if (Appearance.squareCover) 0.dp else base
        "square" -> 0.dp
        "circle" -> 2000.dp
        else -> r(base)
    }

    val pill: Shape get() = if (s == null) CircleShape else RoundedCornerShape(percent = (50 * radius.coerceAtMost(1f)).roundToInt())
}

@Composable
fun headingCase(text: String): String {
    val locale = LocalConfiguration.current.locales[0]
    return when (MonoStyle.headings) {
        "upper" -> text.uppercase(locale)
        "lower" -> text.lowercase(locale)
        else -> text
    }
}

fun Modifier.monoShadow(elevation: Dp, shape: Shape, color: Color = DefaultShadowColor): Modifier =
    if (MonoStyle.shadows) shadow(elevation, shape, ambientColor = color, spotColor = color) else this

fun Modifier.monoGlow(shape: Shape, color: Color): Modifier {
    val g = MonoStyle.glow
    return if (g <= 0f) this else shadow(22.dp * g, shape, clip = false, ambientColor = color, spotColor = color)
}
