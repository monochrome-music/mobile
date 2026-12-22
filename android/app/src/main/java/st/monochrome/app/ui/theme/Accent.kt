package st.monochrome.app.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import st.monochrome.app.data.CoverArt

private val cache = ConcurrentHashMap<String, Color>()

private fun tune(argb: Int): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(argb, hsl)
    hsl[1] = hsl[1].coerceIn(0f, 0.75f)
    hsl[2] = hsl[2].coerceIn(0.52f, 0.72f)
    if (hsl[1] < 0.08f) hsl[2] = 0.72f
    return Color(ColorUtils.HSLToColor(hsl))
}

@Composable
fun rememberAccent(artwork: String?): State<Color> {
    val url = CoverArt.of(artwork)
    val context = LocalContext.current
    val dynamic = Appearance.dynamicActive
    val fallback = Mono.DefaultAccent
    var target by remember { mutableStateOf(url?.takeIf { dynamic }?.let { cache[it] } ?: fallback) }
    LaunchedEffect(url, dynamic, fallback) {
        if (url == null || !dynamic) {
            target = fallback
            return@LaunchedEffect
        }
        cache[url]?.let {
            target = it
            return@LaunchedEffect
        }
        val color = withContext(Dispatchers.Default) {
            val req = ImageRequest.Builder(context).data(url).size(Size(128, 128)).allowHardware(false).build()
            val result = SingletonImageLoader.get(context).execute(req) as? SuccessResult ?: return@withContext null
            val palette = Palette.from(result.image.toBitmap()).maximumColorCount(16).generate()
            val swatch = palette.vibrantSwatch ?: palette.lightVibrantSwatch ?: palette.mutedSwatch ?: palette.dominantSwatch
            swatch?.rgb?.let(::tune)
        }
        if (color != null) {
            cache[url] = color
            target = color
        }
    }
    return animateColorAsState(target, tween(600), label = "accent")
}

fun Color.darken(amount: Float): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(toArgb(), hsl)
    hsl[2] = (hsl[2] * (1 - amount)).coerceIn(0f, 1f)
    return Color(ColorUtils.HSLToColor(hsl))
}

fun Color.contrasting(): Color = if (luminance() > 0.4f) Color.Black else Color.White
