package st.monochrome.app.ui.components

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.MonoStyle
import android.graphics.RenderEffect as AndroidRenderEffect

val LocalGlassSource = staticCompositionLocalOf<GraphicsLayer?> { null }

val glassSupported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && MonoStyle.blur

fun Modifier.glassSource(layer: GraphicsLayer): Modifier = if (!glassSupported) this else drawWithContent {
    layer.record { this@drawWithContent.drawContent() }
    drawLayer(layer)
}

fun Modifier.glass(shape: Shape): Modifier = composed {
    val source = LocalGlassSource.current
    if (source == null || !glassSupported) return@composed clip(shape).background(Mono.Elevated)
    val behind = rememberGraphicsLayer()
    var at by remember { mutableStateOf(Offset.Zero) }
    val base = Mono.Elevated
    val light = base.luminance() > 0.5f
    onGloballyPositioned { at = it.positionInRoot() }.clip(shape).drawWithCache {
        val lens = if (Build.VERSION.SDK_INT >= 33) lensEffect(size, density, base, light) else null
        val r = 22.dp.toPx()
        behind.renderEffect = lens ?: BlurEffect(r, r, TileMode.Clamp)
        onDrawBehind {
            behind.record { translate(-at.x, -at.y) { drawLayer(source) } }
            drawLayer(behind)
            if (lens == null) drawRect(base.copy(alpha = 0.72f))
        }
    }
}

private const val LENS = """
uniform shader content;
uniform float2 size;
uniform float bevel;
uniform float reach;
uniform float split;
uniform float dp;
uniform float shine;
uniform float pale;
layout(color) uniform half4 tint;

half4 main(float2 at) {
    float2 mid = size * 0.5;
    float round = min(mid.x, mid.y);
    float2 from = at - mid;
    float2 spine = clamp(from, round - mid, mid - round);
    float2 out_ = from - spine;
    float far = length(out_);
    float2 n = far > 0.001 ? out_ / far : float2(0.0, -1.0);
    float depth = max(round - far, 0.0);
    float t = 1.0 - clamp(depth / bevel, 0.0, 1.0);
    float slope = 1.0 - sqrt(max(1.0 - t * t, 0.0));
    float2 bend = -n * reach * slope;
    float2 low = float2(0.5);
    float2 high = size - 0.5;
    half3 seen = half3(
        content.eval(clamp(at + bend * (1.0 - split), low, high)).r,
        content.eval(clamp(at + bend, low, high)).g,
        content.eval(clamp(at + bend * (1.0 + split), low, high)).b);
    float bright = dot(float3(seen), float3(0.2126, 0.7152, 0.0722));
    float clash = pale > 0.5 ? 1.0 - bright : bright;
    seen = mix(seen, tint.rgb, half(mix(0.46, 0.76, smoothstep(0.1, 0.8, clash))));
    float facing = dot(n, float2(-0.5145, -0.8575));
    float rim = smoothstep(1.6 * dp, 0.3 * dp, depth);
    float lit = facing > 0.0 ? facing * facing : 0.45 * facing * facing;
    float glow = slope * 0.10 * max(facing, 0.0);
    float shade = slope * 0.12 * (1.0 - abs(facing));
    seen = seen * half(1.0 - shade) + half3((rim * (0.08 + 0.42 * lit) + glow) * shine);
    return half4(clamp(seen, 0.0, 1.0), 1.0);
}
"""

@RequiresApi(33)
private fun lensEffect(size: Size, density: Float, tint: Color, light: Boolean): RenderEffect? = runCatching {
    val round = size.minDimension / 2
    val shader = RuntimeShader(LENS)
    shader.setFloatUniform("size", size.width, size.height)
    shader.setFloatUniform("bevel", minOf(18f * density, round))
    shader.setFloatUniform("reach", round * 0.9f)
    shader.setFloatUniform("split", 0.08f)
    shader.setFloatUniform("dp", density)
    shader.setFloatUniform("pale", if (light) 1f else 0f)
    shader.setFloatUniform("shine", if (light) 1.4f else 1f)
    shader.setColorUniform("tint", tint.toArgb())
    val r = 7f * density
    AndroidRenderEffect.createChainEffect(
        AndroidRenderEffect.createRuntimeShaderEffect(shader, "content"),
        AndroidRenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP),
    ).asComposeRenderEffect()
}.getOrNull()

@Composable
fun PressButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    enabled: Boolean = true,
    pressed: Float = 0.86f,
    circle: Color = Color.Transparent,
    content: @Composable BoxScope.() -> Unit,
) {
    val press = remember { MutableInteractionSource() }
    val down by press.collectIsPressedAsState()
    val s = animateFloatAsState(if (down) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 600f), label = "press")
    Box(
        modifier.size(size).clip(CircleShape)
            .clickable(press, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .graphicsLayer {
                val k = 1f - (1f - pressed) * s.value
                scaleX = k
                scaleY = k
                alpha = (1f - 0.15f * s.value).coerceIn(0f, 1f)
            },
        contentAlignment = Alignment.Center,
    ) {
        if (circle != Color.Transparent) Box(Modifier.size(size - 4.dp).background(circle, CircleShape))
        content()
    }
}
