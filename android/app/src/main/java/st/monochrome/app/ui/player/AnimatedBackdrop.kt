package st.monochrome.app.ui.player

import android.graphics.Bitmap
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.math.hypot
import kotlin.math.roundToInt
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import st.monochrome.app.ui.theme.darken

private const val FLOW = """
uniform shader img;
uniform float2 res;
uniform float2 isz;
uniform float t;

float2 rot(float2 p, float a) {
    float c = cos(a);
    float s = sin(a);
    return float2(c * p.x - s * p.y, s * p.x + c * p.y);
}

half3 tap(float2 q) {
    return img.eval((q + 0.5) * isz).rgb;
}

half4 main(float2 fc) {
    float2 p = (fc - 0.5 * res) / max(res.x, res.y);
    p = rot(p, t * 0.04) * 0.78;
    float2 q = p;
    q += 0.11 * float2(sin(p.y * 3.1 + t * 0.23), cos(p.x * 2.6 - t * 0.19));
    q += 0.07 * float2(sin(q.y * 5.2 - t * 0.15 + 1.7), cos(q.x * 4.7 + t * 0.21 + 0.4));
    q += 0.035 * float2(sin(q.x * 8.3 + t * 0.31), cos(q.y * 7.9 - t * 0.27));
    q = rot(q, 0.35 * sin(t * 0.05 + length(q) * 2.2));
    float r = 0.075;
    half3 c = tap(q) * 0.36
        + (tap(q + float2(r, 0.0)) + tap(q - float2(r, 0.0)) + tap(q + float2(0.0, r)) + tap(q - float2(0.0, r))) * 0.11
        + (tap(q + float2(r, r) * 1.6) + tap(q - float2(r, r) * 1.6) + tap(q + float2(r, -r) * 1.6) + tap(q - float2(r, -r) * 1.6)) * 0.05;
    half l = dot(c, half3(0.2126, 0.7152, 0.0722));
    c = mix(half3(l), c, 1.55);
    c = clamp(c, 0.0, 1.0) * 0.82;
    return half4(c, 1.0);
}
"""

@Composable
fun AnimatedBackdrop(artwork: String?, accent: Color, playing: Boolean) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (Build.VERSION.SDK_INT >= 33) {
            val bitmap by rememberCoverBitmap(artwork)
            val time = rememberPlaybackClock(playing)
            Crossfade(bitmap, animationSpec = tween(1100), label = "backdrop") { bmp ->
                if (bmp != null) FlowLayer(bmp, time) else Gradient(accent)
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.3f),
                        0.5f to Color.Black.copy(alpha = 0.4f),
                        1f to Color.Black.copy(alpha = 0.68f),
                    ),
                ),
            )
        } else {
            DriftingFallback(artwork, accent, playing)
        }
    }
}

@Composable
private fun rememberCoverBitmap(artwork: String?): androidx.compose.runtime.State<Bitmap?> {
    val context = LocalContext.current
    return produceState<Bitmap?>(null, artwork) {
        if (artwork == null) return@produceState
        val req = ImageRequest.Builder(context).data(artwork).size(48).allowHardware(false).build()
        value = runCatching { SingletonImageLoader.get(context).execute(req).image?.toBitmap() }.getOrNull()
    }
}

@Composable
private fun rememberPlaybackClock(playing: Boolean): FloatState {
    val t = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                t.floatValue += ((now - last) / 1e9f).coerceAtMost(0.1f)
                last = now
            }
        }
    }
    return t
}

@RequiresApi(33)
@Composable
private fun FlowLayer(bitmap: Bitmap, time: FloatState) {
    val shader = remember(bitmap) {
        RuntimeShader(FLOW).apply {
            setInputShader("img", android.graphics.BitmapShader(bitmap, android.graphics.Shader.TileMode.MIRROR, android.graphics.Shader.TileMode.MIRROR).apply { filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR })
            setFloatUniform("isz", bitmap.width.toFloat(), bitmap.height.toFloat())
        }
    }
    val brush = remember(shader) { ShaderBrush(shader) }
    val layer = rememberGraphicsLayer()
    Box(
        Modifier.fillMaxSize().drawBehind {
            val w = (size.width / 12f).roundToInt().coerceAtLeast(1)
            val h = (size.height / 12f).roundToInt().coerceAtLeast(1)
            shader.setFloatUniform("res", w.toFloat(), h.toFloat())
            shader.setFloatUniform("t", time.floatValue + 37f)
            layer.compositingStrategy = CompositingStrategy.Offscreen
            layer.record(IntSize(w, h)) { drawRect(brush) }
            scale(size.width / w, size.height / h, pivot = Offset.Zero) { drawLayer(layer) }
        },
    )
}

@Composable
private fun Gradient(accent: Color) {
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                0f to accent.darken(0.45f),
                0.6f to accent.darken(0.8f),
                1f to Color.Black,
            ),
        ),
    )
}

@Composable
private fun DriftingFallback(artwork: String?, accent: Color, playing: Boolean) {
    val inf = rememberInfiniteTransition(label = "drift")
    val spin by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(90_000, easing = LinearEasing)), label = "spin")
    val breathe by inf.animateFloat(1.02f, 1.2f, infiniteRepeatable(tween(14_000), RepeatMode.Reverse), label = "breathe")
    Gradient(accent)
    if (Build.VERSION.SDK_INT >= 31 && artwork != null) {
        AsyncImage(
            model = artwork,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
                .graphicsLayer {
                    val cover = hypot(size.width, size.height) / size.minDimension.coerceAtLeast(1f)
                    val zoom = if (playing) cover * breathe else 1.8f
                    if (playing) rotationZ = spin
                    scaleX = zoom
                    scaleY = zoom
                }
                .blur(80.dp)
                .alpha(0.6f),
        )
    }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f))))
}
