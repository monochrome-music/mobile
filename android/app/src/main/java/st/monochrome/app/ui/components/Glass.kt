package st.monochrome.app.ui.components

import android.graphics.RuntimeShader
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.ExperimentalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.monotonicFrameClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

private class SteadyClock(private val source: MonotonicFrameClock) : MonotonicFrameClock {
    private var last = 0L
    private var steady = 0L

    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = source.withFrameNanos { now ->
        if (now != last) {
            steady += (now - last).coerceIn(0L, 24_000_000L)
            last = now
        }
        onFrame(steady)
    }
}

@OptIn(ExperimentalComposeApi::class)
@Composable
private fun rememberSteadyScope(): CoroutineScope {
    val scope = rememberCoroutineScope()
    return remember { CoroutineScope(scope.coroutineContext + SteadyClock(scope.coroutineContext.monotonicFrameClock)) }
}

@Stable
class GlassTouch(private val scope: CoroutineScope) {
    private val spring = Animatable(0f)
    private var job: Job? = null
    private var since = 0L
    var at by mutableStateOf(Offset.Zero)
        private set
    val press get() = spring.value

    fun down(where: Offset) {
        at = where
        since = SystemClock.uptimeMillis()
        job?.cancel()
        job = scope.launch { spring.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 520f)) }
    }

    fun move(where: Offset) {
        at = where
    }

    fun up() {
        val rest = (130 - (SystemClock.uptimeMillis() - since)).coerceAtLeast(0)
        val rising = job
        job = scope.launch {
            delay(rest)
            rising?.cancel()
            spring.animateTo(0f, spring(dampingRatio = 1f, stiffness = 260f, visibilityThreshold = 0.002f))
        }
    }
}

@Composable
fun rememberGlassTouch(): GlassTouch {
    val scope = rememberSteadyScope()
    return remember { GlassTouch(scope) }
}

fun Modifier.glassTouch(touch: GlassTouch): Modifier = pointerInput(touch) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        touch.down(first.position)
        try {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == first.id } ?: break
                if (!change.pressed) break
                touch.move(change.position)
            }
        } finally {
            touch.up()
        }
    }
}

fun Modifier.swell(touch: GlassTouch, by: Dp = 12.dp, most: Float = 0.14f): Modifier = graphicsLayer {
    val k = 1f + (by.toPx() / size.width.coerceAtLeast(1f)).coerceAtMost(most) * touch.press
    scaleX = k
    scaleY = k
}

private fun DrawScope.glow(touch: GlassTouch, light: Boolean) {
    val p = touch.press.coerceIn(0f, 1f)
    if (p <= 0.01f) return
    val c = Color.White
    val k = if (light) 0.55f else 0.2f
    drawRect(c.copy(alpha = k * 0.25f * p))
    drawRect(Brush.radialGradient(listOf(c.copy(alpha = k * p), c.copy(alpha = 0f)), touch.at, 90.dp.toPx()))
}

fun Modifier.glass(shape: Shape, touch: GlassTouch? = null): Modifier = composed {
    val source = LocalGlassSource.current
    val base = Mono.Elevated
    val light = base.luminance() > 0.5f
    if (source == null || !glassSupported) return@composed clip(shape).drawBehind {
        drawRect(base)
        touch?.let { glow(it, light) }
    }
    val behind = rememberGraphicsLayer()
    val lens = remember { lens() }
    var at by remember { mutableStateOf(Offset.Zero) }
    onGloballyPositioned { at = it.positionInRoot() }.clip(shape).drawBehind {
        val r = 22.dp.toPx()
        behind.renderEffect = lens?.effect(size, density, base, light, 7.dp.toPx(), 0.46f, 0.76f, size.minDimension * 0.45f, 1f, touch) ?: BlurEffect(r, r, TileMode.Clamp)
        behind.record { translate(-at.x, -at.y) { drawLayer(source) } }
        drawLayer(behind)
        if (lens == null) drawRect(base.copy(alpha = 0.72f))
        touch?.let { glow(it, light) }
    }
}

@Composable
fun GlassTabs(
    count: Int,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    item: @Composable BoxScope.(Int) -> Unit,
) {
    val scope = rememberSteadyScope()
    val touch = remember { GlassTouch(scope) }
    val spot = remember { Animatable(selected.coerceAtLeast(0).toFloat()) }
    val shown = animateFloatAsState(if (selected >= 0) 1f else 0f, tween(220), label = "pill")
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val select by rememberUpdatedState(onSelect)
    val now by rememberUpdatedState(selected)
    val source = LocalGlassSource.current
    val bar = rememberGraphicsLayer()
    val held = rememberGraphicsLayer()
    val lens = remember { lens() }.takeIf { source != null && glassSupported }
    val base = Mono.Elevated
    val lit = Mono.Text.copy(alpha = 0.14f)
    val light = base.luminance() > 0.5f
    var at by remember { mutableStateOf(Offset.Zero) }
    val settle: (Float) -> Unit = { to -> scope.launch { spot.animateTo(to, spring(dampingRatio = 0.88f, stiffness = 420f)) } }
    LaunchedEffect(selected) { if (selected >= 0) settle(selected.toFloat()) }

    fun DrawScope.pill(): Rect {
        val pad = 4.dp.toPx()
        val w = (size.width - pad * 2) / count
        val i = if (rtl) count - 1 - spot.value else spot.value
        val stretch = (abs(spot.velocity) * 0.012f).coerceAtMost(0.12f)
        val grow = 7.dp.toPx() * touch.press
        val wide = w * (1f + stretch) + grow * 2
        val tall = (size.height - pad * 2) * (1f - stretch * 0.5f) + grow * 2
        return Rect(Offset(pad + w * (i + 0.5f) - wide / 2, (size.height - tall) / 2), Size(wide, tall))
    }

    Box(
        modifier.onGloballyPositioned { at = it.positionInRoot() }.swell(touch).pointerInput(count, rtl) {
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                first.consume()
                val cell = size.width.toFloat() / count
                fun place(x: Float) = (x / cell - 0.5f).coerceIn(0f, count - 1f).let { if (rtl) count - 1 - it else it }
                val tapped = place(first.position.x).roundToInt()
                var goal = -1
                var dragged = false
                touch.down(first.position)
                if (now < 0) scope.launch { spot.snapTo(tapped.toFloat()) } else settle(tapped.toFloat())
                try {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == first.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            goal = if (dragged) place(change.position.x).roundToInt() else tapped
                            break
                        }
                        if (abs(change.position.x - first.position.x) > viewConfiguration.touchSlop) dragged = true
                        touch.move(change.position)
                        if (dragged) scope.launch { spot.animateTo(place(change.position.x), spring(dampingRatio = 0.8f, stiffness = 1200f)) }
                        change.consume()
                    }
                } finally {
                    touch.up()
                    settle((if (goal >= 0) goal else now).coerceAtLeast(0).toFloat())
                }
                if (goal >= 0) select(goal)
            }
        }.drawWithContent {
            drawContent()
            val p = touch.press.coerceIn(0f, 1f)
            if (lens == null || source == null || p <= 0.01f) return@drawWithContent
            val spotAt = pill()
            held.renderEffect = lens.effect(spotAt.size, density, base, light, 0f, 0f, 0f, 5.dp.toPx(), p, null)
            held.setRoundRectOutline(cornerRadius = spotAt.height / 2)
            held.clip = true
            held.topLeft = IntOffset(spotAt.left.roundToInt(), spotAt.top.roundToInt())
            held.record(size = IntSize(spotAt.width.roundToInt(), spotAt.height.roundToInt())) {
                translate(-spotAt.left, -spotAt.top) {
                    translate(-at.x, -at.y) { drawLayer(source) }
                    scale(1f + 0.1f * p, spotAt.center) { drawLayer(bar) }
                }
                drawRect(lit.copy(alpha = lit.alpha * maxOf(shown.value, p)))
            }
            drawLayer(held)
        },
    ) {
        Box(
            Modifier.fillMaxSize().drawWithContent {
                if (lens == null) return@drawWithContent drawContent()
                bar.record { this@drawWithContent.drawContent() }
                drawLayer(bar)
            }.glass(CircleShape, touch).drawBehind {
                val a = if (lens != null && touch.press > 0.01f) 0f else maxOf(shown.value, touch.press.coerceIn(0f, 1f))
                val r = pill()
                drawRoundRect(lit.copy(alpha = lit.alpha * a), r.topLeft, r.size, CornerRadius(r.height / 2))
            },
        ) {
            Row(Modifier.fillMaxSize().padding(4.dp)) {
                repeat(count) { i ->
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .selectable(i == selected, remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(i) },
                        contentAlignment = Alignment.Center,
                    ) { item(i) }
                }
            }
        }
    }
}

private const val LENS = """
uniform shader content;
uniform float2 size;
uniform float bevel;
uniform float thick;
uniform float dp;
uniform float shine;
uniform float pale;
uniform float2 cover;
uniform float2 finger;
uniform float press;
uniform float strength;
layout(color) uniform half4 tint;

float carry(float slope, float height, float index) {
    float incidence = atan(slope);
    float inside = asin(sin(incidence) / index);
    return height * tan(incidence - inside);
}

half4 main(float2 at) {
    float2 mid = size * 0.5;
    float round = min(mid.x, mid.y);
    float2 from = at - mid;
    float2 off = from - clamp(from, round - mid, mid - round);
    float far = length(off);
    float2 n = far > 0.001 ? off / far : float2(0.0, -1.0);
    float depth = max(round - far, 0.0);
    float t = clamp(depth / bevel, 0.004, 1.0);
    float u = 1.0 - t;
    float body = max(1.0 - u * u * u * u, 0.0001);
    float height = thick * (0.6 + 0.4 * pow(body, 0.25));
    float slope = u * u * u / pow(body, 0.75);
    float2 toward = finger - at;
    float near = press * exp(-dot(toward, toward) / (3600.0 * dp * dp));
    float2 pull = toward * 0.16 * near;
    float2 low = float2(0.5);
    float2 high = size - 0.5;
    half3 seen = half3(
        content.eval(clamp(at + pull - n * strength * carry(slope, height, 1.45), low, high)).r,
        content.eval(clamp(at + pull - n * strength * carry(slope, height, 1.50), low, high)).g,
        content.eval(clamp(at + pull - n * strength * carry(slope, height, 1.55), low, high)).b);
    float bright = dot(float3(seen), float3(0.2126, 0.7152, 0.0722));
    float clash = pale > 0.5 ? 1.0 - bright : bright;
    seen = mix(seen, tint.rgb, half(mix(cover.x, cover.y, smoothstep(0.1, 0.8, clash))));
    float cosine = 1.0 / sqrt(1.0 + slope * slope);
    float fresnel = 0.04 + 0.96 * pow(1.0 - cosine, 5.0);
    float facing = dot(n, float2(-0.5145, -0.8575));
    float lit = facing > 0.0 ? 0.2 + 0.8 * facing * facing : 0.2 + 0.35 * facing * facing;
    float rim = (fresnel - 0.04) * lit * (0.75 + 0.5 * near) * shine * strength;
    return half4(clamp(seen + half3(rim), 0.0, 1.0), 1.0);
}
"""

private interface Lens {
    fun effect(size: Size, density: Float, tint: Color, light: Boolean, blur: Float, least: Float, most: Float, thick: Float, strength: Float, touch: GlassTouch?): RenderEffect?
}

private fun lens(): Lens? = if (Build.VERSION.SDK_INT >= 33) runCatching { ShaderLens() }.getOrNull() else null

@RequiresApi(33)
private class ShaderLens : Lens {
    private val shader = RuntimeShader(LENS)

    override fun effect(size: Size, density: Float, tint: Color, light: Boolean, blur: Float, least: Float, most: Float, thick: Float, strength: Float, touch: GlassTouch?): RenderEffect? {
        val round = size.minDimension / 2
        if (round <= 0f) return null
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("bevel", minOf(18f * density, round))
        shader.setFloatUniform("thick", thick)
        shader.setFloatUniform("strength", strength)
        shader.setFloatUniform("dp", density)
        shader.setFloatUniform("pale", if (light) 1f else 0f)
        shader.setFloatUniform("shine", if (light) 1.4f else 1f)
        shader.setFloatUniform("cover", least, most)
        shader.setFloatUniform("finger", touch?.at?.x ?: 0f, touch?.at?.y ?: 0f)
        shader.setFloatUniform("press", touch?.press?.coerceIn(0f, 1f) ?: 0f)
        shader.setColorUniform("tint", tint.toArgb())
        val bend = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
        if (blur <= 0f) return bend.asComposeRenderEffect()
        return AndroidRenderEffect.createChainEffect(bend, AndroidRenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP)).asComposeRenderEffect()
    }
}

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
