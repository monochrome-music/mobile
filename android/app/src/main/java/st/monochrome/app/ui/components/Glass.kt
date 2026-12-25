package st.monochrome.app.ui.components

import androidx.compose.foundation.layout.RowScope
import android.graphics.RuntimeShader
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.geometry.lerp
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.ScrollState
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
import androidx.compose.ui.graphics.drawscope.scale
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

@Stable
class GlassSource(val layer: GraphicsLayer, val view: View, val idle: Boolean) {
    var at by mutableStateOf(Offset.Zero)
    var users by mutableIntStateOf(0)
    var tick by mutableIntStateOf(0)
}

@Composable
fun rememberGlassSource(idle: Boolean = false): GlassSource {
    val layer = rememberGraphicsLayer()
    val view = LocalView.current
    return remember(layer, view) { GlassSource(layer, view, idle) }
}

val LocalGlassSource = staticCompositionLocalOf<GlassSource?> { null }

val glassSupported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && MonoStyle.glass

fun Modifier.glassSource(source: GlassSource): Modifier = if (!glassSupported) this else onGloballyPositioned { source.at = it.positionInRoot() }.drawWithContent {
    val used = source.users > 0
    if (source.idle && !used) return@drawWithContent drawContent()
    source.layer.compositingStrategy = CompositingStrategy.Offscreen
    source.layer.record { this@drawWithContent.drawContent() }
    drawLayer(source.layer)
    if (used) Snapshot.withoutReadObservation { source.tick++ }
}

class SteadyClock(private val source: MonotonicFrameClock, private val most: Long = 24_000_000L) : MonotonicFrameClock {
    private var last = 0L
    private var steady = 0L

    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = source.withFrameNanos { now ->
        if (now != last) {
            steady += (now - last).coerceIn(0L, most)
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
        job = scope.launch { spring.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 760f)) }
    }

    fun move(where: Offset) {
        at = where
    }

    fun up(least: Long = 130) {
        val rest = (least - (SystemClock.uptimeMillis() - since)).coerceAtLeast(0)
        val rising = job
        job = scope.launch {
            delay(rest)
            rising?.cancel()
            spring.animateTo(0f, spring(dampingRatio = 1f, stiffness = 340f, visibilityThreshold = 0.002f))
        }
    }
}

@Composable
fun rememberGlassTouch(): GlassTouch {
    val scope = rememberSteadyScope()
    return remember { GlassTouch(scope) }
}

fun Modifier.glassTouch(touch: GlassTouch, scrolls: Boolean = false): Modifier = pointerInput(touch, scrolls) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        touch.down(first.position)
        try {
            while (true) {
                val change = awaitPointerEvent(if (scrolls) PointerEventPass.Final else PointerEventPass.Initial).changes.firstOrNull { it.id == first.id } ?: break
                if (!change.pressed || scrolls && change.isConsumed) break
                touch.move(change.position)
            }
        } finally {
            touch.up()
        }
    }
}

fun Modifier.swell(touch: GlassTouch, by: Dp = 12.dp, most: Float = 0.14f): Modifier = if (!glassSupported) this else graphicsLayer {
    val k = 1f + (by.toPx() / size.width.coerceAtLeast(1f)).coerceAtMost(most) * touch.press
    val far = 26.dp.toPx()
    val dx = pull(touch.at.x, size.width, far) * touch.press
    val dy = pull(touch.at.y, size.height, far) * touch.press
    val reach = 7.dp.toPx()
    translationX = dx * reach
    translationY = dy * reach
    val give = (reach / size.width.coerceAtLeast(1f)).coerceAtMost(0.1f)
    scaleX = k * (1f + (abs(dx) - abs(dy) * 0.5f) * give)
    scaleY = k * (1f + (abs(dy) - abs(dx) * 0.5f) * give)
}

private fun pull(at: Float, size: Float, far: Float): Float {
    val past = if (at < 0f) at else if (at > size) at - size else 0f
    return past / (abs(past) + far)
}

fun Modifier.glassButton(shape: Shape = CircleShape, scrolls: Boolean = false, fill: Color? = null, onClick: () -> Unit): Modifier = composed {
    val touch = rememberGlassTouch()
    swell(touch, 10.dp, 0.2f).glassTouch(touch, scrolls)
        .then(if (fill == null) Modifier.glass(shape, touch) else Modifier.clip(shape).background(fill))
        .clickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClick = onClick)
}

internal fun DrawScope.glow(touch: GlassTouch, light: Boolean) {
    val p = touch.press.coerceIn(0f, 1f)
    if (p <= 0.01f) return
    val c = Color.White
    val k = if (light) 0.55f else 0.14f
    drawRect(c.copy(alpha = k * 0.25f * p))
    drawRect(Brush.radialGradient(listOf(c.copy(alpha = k * p), c.copy(alpha = 0f)), touch.at, 90.dp.toPx()))
}

fun Modifier.glass(shape: Shape, touch: GlassTouch? = null, clear: Boolean = false): Modifier = composed {
    val source = LocalGlassSource.current
    val base = if (clear) Color.White.copy(alpha = 0.12f) else Mono.Elevated
    val light = !clear && base.luminance() > 0.5f
    if (source == null || !glassSupported) return@composed clip(shape).drawBehind {
        drawRect(base)
        touch?.let { glow(it, light) }
    }
    val behind = rememberGraphicsLayer()
    val lens = remember { lens() }
    var at by remember { mutableStateOf(Offset.Zero) }
    onGloballyPositioned { at = it.positionInRoot() }.clip(shape).drawBehind {
        val r = 22.dp.toPx()
        behind.renderEffect = if (clear) lens?.effect(size, density, Color.White, false, 0f, 0.13f, 0.05f, minOf(size.minDimension * 0.45f, 24.dp.toPx()), 1f, 1.5f + (touch?.press ?: 0f).coerceIn(0f, 1f), touch) else lens?.effect(size, density, base, light, (7f - 4f * (touch?.press ?: 0f).coerceIn(0f, 1f)).dp.toPx(), 0.46f - 0.2f * (touch?.press ?: 0f).coerceIn(0f, 1f), 0.76f - 0.2f * (touch?.press ?: 0f).coerceIn(0f, 1f), size.minDimension * 0.45f, 1f, 1f + (touch?.press ?: 0f).coerceIn(0f, 1f), touch) ?: BlurEffect(r, r, TileMode.Clamp)
        behind.record { translate(source.at.x - at.x, source.at.y - at.y) { drawLayer(source.layer) } }
        drawLayer(behind)
        if (lens == null) drawRect(if (clear) base else base.copy(alpha = 0.72f))
        touch?.let { glow(it, light) }
    }
}

private class Cells(val count: Int) {
    var strip: LayoutCoordinates? = null
    val items = arrayOfNulls<LayoutCoordinates>(count)

    fun span(i: Int): Offset? {
        val s = strip?.takeIf { it.isAttached } ?: return null
        val c = items[i]?.takeIf { it.isAttached } ?: return null
        val r = s.localBoundingBoxOf(c, clipBounds = false)
        return Offset(r.center.x, r.width)
    }

    fun at(spot: Float): Offset? {
        val i = spot.coerceIn(0f, count - 1f)
        val low = span(i.toInt()) ?: return null
        val high = span((i.toInt() + 1).coerceAtMost(count - 1)) ?: return null
        return lerp(low, high, i - i.toInt())
    }

    fun hit(x: Float): Int = (0 until count).minByOrNull { i -> span(i)?.let { (abs(x - it.x) - it.y / 2).coerceAtLeast(0f) } ?: Float.MAX_VALUE } ?: 0

    fun place(x: Float): Float {
        for (i in 0 until count - 1) {
            val a = span(i)?.x ?: return 0f
            val b = span(i + 1)?.x ?: return 0f
            if (a != b && (x - a) / (b - a) in 0f..1f) return i + (x - a) / (b - a)
        }
        return hit(x).toFloat()
    }
}

private class Jelly(private val scope: CoroutineScope, private val speed: () -> Float) {
    private var job: Job? = null
    var value by mutableFloatStateOf(0f)
        private set

    fun wake() {
        if (job?.isActive == true) return
        job = scope.launch {
            var last = withFrameNanos { it }
            var rate = 0f
            var still = 0
            while (still < 12) {
                val now = withFrameNanos { it }
                val dt = (now - last) / 1_000_000_000f
                last = now
                val goal = (abs(speed()) * 0.12f).coerceAtMost(1f)
                rate += (900f * (goal - value) - 27f * rate) * dt
                value += rate * dt
                still = if (goal < 0.01f && abs(value) < 0.004f && abs(rate) < 0.05f) still + 1 else 0
            }
            value = 0f
        }
    }
}

@Composable
fun GlassTabs(
    count: Int,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState? = null,
    buttons: Boolean = false,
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
    val plate = rememberGraphicsLayer()
    val icons = rememberGraphicsLayer()
    val held = rememberGraphicsLayer()
    val lively = glassSupported
    val drop = remember(source, buttons, lively) { if (source != null && !buttons && lively) drop() else null }
    val jelly = remember { Jelly(scope) { spot.velocity } }
    var at by remember { mutableStateOf(Offset.Zero) }
    val lit = Mono.Text.copy(alpha = 0.14f)
    val cells = remember(count) { Cells(count) }
    var laid by remember { mutableIntStateOf(0) }
    val settle: (Float) -> Unit = { to ->
        jelly.wake()
        scope.launch { spot.animateTo(to, spring(dampingRatio = 0.9f, stiffness = 440f)) }
    }
    LaunchedEffect(selected) {
        if (selected < 0) return@LaunchedEffect
        settle(selected.toFloat())
        if (scroll == null) return@LaunchedEffect
        withFrameNanos { }
        val strip = cells.strip ?: return@LaunchedEffect
        val off = (cells.span(selected)?.x ?: return@LaunchedEffect) - strip.size.width / 2f
        scroll.animateScrollBy(if (rtl) -off else off)
    }

    fun DrawScope.pill(): Rect {
        laid
        scroll?.value
        val cell = cells.at(spot.value) ?: return Rect.Zero
        val p = if (buttons || !glassSupported) 0f else touch.press
        val soft = jelly.value * p.coerceIn(0f, 1f)
        val wide = (cell.y + size.height * 0.3f * p) * (1f - 0.22f * soft)
        val tall = (size.height - 8.dp.toPx() + (size.height * 0.19f + 8.dp.toPx()) * p) * (1f + 0.09f * soft)
        return Rect(Offset(cell.x - wide / 2, (size.height - tall) / 2), Size(wide, tall))
    }

    Box(
        modifier.swell(touch, 12.dp).pointerInput(count, scroll) {
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val tapped = cells.hit(first.position.x)
                val slides = scroll == null || scroll.maxValue == 0 || tapped == now
                var goal = -1
                var dragged = false
                var pressed = false
                fun press() {
                    pressed = true
                    touch.down(first.position)
                    if (now < 0) scope.launch { spot.snapTo(tapped.toFloat()) } else settle(tapped.toFloat())
                }
                val soon = if (slides) null else scope.launch { delay(90); press() }
                if (slides) {
                    first.consume()
                    press()
                }
                try {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == first.id } ?: break
                        if (!change.pressed) {
                            val away = buttons && change.position.y !in -40.dp.toPx()..size.height + 40.dp.toPx()
                            if (!change.isConsumed && !away) goal = if (dragged) cells.place(change.position.x).roundToInt() else tapped
                            change.consume()
                            break
                        }
                        if (abs(change.position.x - first.position.x) > viewConfiguration.touchSlop) dragged = true
                        if (!slides) {
                            if (dragged) break
                            continue
                        }
                        touch.move(change.position)
                        if (dragged) jelly.wake()
                        if (dragged) scope.launch { spot.animateTo(cells.place(change.position.x), spring(dampingRatio = 0.8f, stiffness = 1200f)) }
                        change.consume()
                    }
                } finally {
                    soon?.cancel()
                    if (goal >= 0 && !pressed) press()
                    if (pressed) {
                        touch.up(if (goal >= 0 && !buttons && abs(spot.value - goal) > 0.3f) 230 else 130)
                        settle((if (goal >= 0) goal else if (now >= 0) now else tapped).toFloat())
                    }
                }
                if (goal >= 0) select(goal)
            }
        }.onGloballyPositioned { at = it.positionInRoot() }.drawWithContent {
            drawContent()
            val p = touch.press
            if (drop == null || source == null || p <= 0.002f) return@drawWithContent
            val r = pill()
            if (r.width <= 0f) return@drawWithContent
            val room = 30.dp.toPx()
            val from = Offset(r.left - room, r.top - room)
            held.renderEffect = drop.effect(r.size, room, density, p.coerceIn(0f, 1f))
            held.alpha = (p * 3f).coerceAtMost(1f)
            held.topLeft = IntOffset(from.x.roundToInt(), from.y.roundToInt())
            held.record(size = IntSize((r.width + room * 2).roundToInt(), (r.height + room * 2).roundToInt())) {
                translate(-from.x, -from.y) {
                    translate(source.at.x - at.x, source.at.y - at.y) { drawLayer(source.layer) }
                    drawLayer(plate)
                    drawRoundRect(lit.copy(alpha = lit.alpha * 0.4f), r.topLeft, r.size, CornerRadius(r.height / 2))
                    scale(1f + 0.12f * p, r.center) { drawLayer(icons) }
                }
            }
            drawLayer(held)
        },
    ) {
        Box(
            Modifier.fillMaxSize().drawWithContent {
                if (drop == null) return@drawWithContent drawContent()
                plate.record { this@drawWithContent.drawContent() }
                drawLayer(plate)
            }.glass(CircleShape, touch),
        )
        Box(
            Modifier.fillMaxSize().drawBehind {
                val r = pill()
                val p = touch.press.coerceIn(0f, 1f)
                val a = maxOf(shown.value, p) * if (drop == null) 1f else 1f - p
                drawRoundRect(lit.copy(alpha = lit.alpha * a), r.topLeft, r.size, CornerRadius(r.height / 2))
            }.drawWithContent {
                if (drop == null) return@drawWithContent drawContent()
                icons.record { this@drawWithContent.drawContent() }
                drawLayer(icons)
            },
        ) {
            Row(
                Modifier.fillMaxSize().onGloballyPositioned { cells.strip = it }.then(if (scroll != null) Modifier.horizontalScroll(scroll) else Modifier).padding(4.dp),
            ) {
                repeat(count) { i ->
                    Box(
                        (if (scroll == null) Modifier.weight(1f) else Modifier).fillMaxHeight()
                            .onGloballyPositioned { cells.items[i] = it; laid++ }
                            .then(
                                if (buttons) Modifier.clickable(remember { MutableInteractionSource() }, null, role = Role.Button) { onSelect(i) }
                                else Modifier.selectable(i == selected, remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(i) },
                            ),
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
uniform float corner;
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
    float round = corner;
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

internal interface Lens {
    fun effect(size: Size, density: Float, tint: Color, light: Boolean, blur: Float, least: Float, most: Float, thick: Float, strength: Float, gleam: Float, touch: GlassTouch?, corner: Float = size.minDimension / 2): RenderEffect?
}

private val shared: Lens? by lazy(LazyThreadSafetyMode.NONE) { if (Build.VERSION.SDK_INT >= 33) runCatching { ShaderLens() }.getOrNull() else null }

internal fun lens(): Lens? = shared

@RequiresApi(33)
private class ShaderLens : Lens {
    private val shader = RuntimeShader(LENS)

    override fun effect(size: Size, density: Float, tint: Color, light: Boolean, blur: Float, least: Float, most: Float, thick: Float, strength: Float, gleam: Float, touch: GlassTouch?, corner: Float): RenderEffect? {
        val round = minOf(corner, size.minDimension / 2)
        if (round <= 0f) return null
        shader.setFloatUniform("corner", round)
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("bevel", minOf(18f * density, round))
        shader.setFloatUniform("thick", thick)
        shader.setFloatUniform("strength", strength)
        shader.setFloatUniform("dp", density)
        shader.setFloatUniform("pale", if (light) 1f else 0f)
        shader.setFloatUniform("shine", (if (light) 1.4f else 1f) * gleam)
        shader.setFloatUniform("cover", least, most)
        shader.setFloatUniform("finger", touch?.at?.x ?: 0f, touch?.at?.y ?: 0f)
        shader.setFloatUniform("press", touch?.press?.coerceIn(0f, 1f) ?: 0f)
        shader.setColorUniform("tint", tint.toArgb())
        val bend = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
        if (blur <= 0f) return bend.asComposeRenderEffect()
        return AndroidRenderEffect.createChainEffect(bend, AndroidRenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP)).asComposeRenderEffect()
    }
}

private const val DROP = """
uniform shader content;
uniform float2 size;
uniform float room;
uniform float dp;
uniform float lift;

float carry(float slope, float height, float index) {
    float incidence = atan(slope);
    return height * tan(incidence - asin(sin(incidence) / index));
}

half4 main(float2 at) {
    float2 mid = size * 0.5;
    float round = min(mid.x, mid.y);
    float2 from = at - room - mid;
    float2 off = from - clamp(from, round - mid, mid - round);
    float far = length(off);
    float2 n = far > 0.001 ? off / far : float2(0.0, -1.0);
    float depth = round - far;
    float inside = clamp(depth + 0.5, 0.0, 1.0);
    if (inside <= 0.0) return half4(0.0);
    float u = 1.0 - clamp(depth / (17.0 * dp), 0.004, 1.0);
    float body = max(1.0 - u * u * u * u, 0.0001);
    float height = 24.0 * dp * lift * (0.6 + 0.4 * pow(body, 0.25));
    float slope = u * u * u / pow(body, 0.75);
    half3 seen = half3(
        content.eval(at + n * carry(slope, height, 1.38)).r,
        content.eval(at + n * carry(slope, height, 1.50)).g,
        content.eval(at + n * carry(slope, height, 1.66)).b);
    float facing = abs(dot(n, float2(-0.5145, -0.8575)));
    float edge = 1.0 - smoothstep(0.4 * dp, 1.5 * dp, depth);
    seen += half3(edge * (0.22 + 0.4 * facing * facing) * lift);
    return half4(clamp(seen, 0.0, 1.0), 1.0) * half(inside);
}
"""

private interface Drop {
    fun effect(size: Size, room: Float, density: Float, lift: Float): RenderEffect
}

private val dropped: Drop? by lazy(LazyThreadSafetyMode.NONE) { if (Build.VERSION.SDK_INT >= 33) runCatching { ShaderDrop() }.getOrNull() else null }

private fun drop(): Drop? = dropped

@RequiresApi(33)
private class ShaderDrop : Drop {
    private val shader = RuntimeShader(DROP)

    override fun effect(size: Size, room: Float, density: Float, lift: Float): RenderEffect {
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("room", room)
        shader.setFloatUniform("dp", density)
        shader.setFloatUniform("lift", lift)
        return AndroidRenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}

@Composable
fun PressButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    enabled: Boolean = true,
    pressed: Float = 0.86f,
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
        content()
    }
}

@Composable
fun ClearButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val touch = rememberGlassTouch()
    Box(
        modifier.size(size).swell(touch, 8.dp).then(if (enabled) Modifier.glassTouch(touch) else Modifier)
            .clickable(remember { MutableInteractionSource() }, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(2.dp).glass(CircleShape, touch, clear = true),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

@Composable
fun ClearGroup(modifier: Modifier = Modifier, room: Dp = 4.dp, content: @Composable RowScope.() -> Unit) {
    val touch = rememberGlassTouch()
    Row(
        modifier.swell(touch, 8.dp).glassTouch(touch).glass(CircleShape, touch, clear = true).padding(horizontal = room),
        verticalAlignment = Alignment.CenterVertically,
    ) { Quiet { content() } }
}
