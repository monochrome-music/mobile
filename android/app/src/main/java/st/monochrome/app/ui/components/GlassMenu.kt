package st.monochrome.app.ui.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import st.monochrome.app.ui.theme.Mono

val LocalGlassStage = staticCompositionLocalOf<GlassSource?> { null }

@Composable
private fun stage(): GlassSource? {
    val view = LocalView.current
    val stage = LocalGlassStage.current?.takeIf { glassSupported && it.view === view }
    if (stage != null) DisposableEffect(stage) {
        stage.users++
        onDispose { stage.users-- }
    }
    return stage
}

private fun toned(base: Color) = if (base.luminance() > 0.5f) lerp(base, Color.White, 0.2f) else lerp(base, Color.White, 0.08f)

private fun DrawScope.pane(source: GlassSource?, behind: GraphicsLayer, at: Offset, r: Rect, corner: Float, base: Color, deep: Boolean = false, bud: Offset = Offset.Zero, budRound: Float = 0f, merge: Float = 0f) {
    if (r.width < 1f || r.height < 1f) return
    val round = corner.coerceAtMost(r.minDimension / 2)
    val tone = toned(base)
    if (source == null) return drawRoundRect(base, r.topLeft, r.size, CornerRadius(round))
    source.tick
    var all = r
    if (budRound > 0.5f) all = Rect(minOf(r.left, bud.x - budRound), minOf(r.top, bud.y - budRound), maxOf(r.right, bud.x + budRound), maxOf(r.bottom, bud.y + budRound))
    all = Rect(floor(all.left - 2f), floor(all.top - 2f), ceil(all.right + 2f), ceil(all.bottom + 2f))
    val soft = 22.dp.toPx()
    val slab = slab()
    behind.renderEffect = slab?.effect(all.size, density, r.translate(-all.topLeft), round, bud - all.topLeft, budRound, merge, tone, base.luminance() > 0.5f, deep) ?: BlurEffect(soft, soft, TileMode.Clamp)
    behind.record(size = IntSize(all.width.roundToInt().coerceAtLeast(1), all.height.roundToInt().coerceAtLeast(1))) {
        translate(source.at.x - at.x - all.left, source.at.y - at.y - all.top) { drawLayer(source.layer) }
    }
    if (slab != null) translate(all.left, all.top) { drawLayer(behind) }
    else clipPath(Path().apply { addRoundRect(RoundRect(r, CornerRadius(round))) }) {
        translate(all.left, all.top) { drawLayer(behind) }
        drawRect(tone.copy(alpha = if (deep) 0.88f else 0.76f), r.topLeft, r.size)
    }
}

private class Spot(private val centered: Boolean, private val room: Int, private val edge: Int, private val top: Int, private val bottom: Int) : PopupPositionProvider {
    var at by mutableStateOf(Offset.Zero)
        private set
    var from by mutableStateOf(Rect.Zero)
        private set

    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val w = popupContentSize.width - room * 2
        val h = popupContentSize.height - room * 2
        val low = windowSize.height - bottom - edge
        val x = (if (centered) anchorBounds.center.x - w / 2 else if (anchorBounds.center.x > windowSize.width / 2) anchorBounds.right - w else anchorBounds.left)
            .coerceIn(edge, (windowSize.width - edge - w).coerceAtLeast(edge))
        val y = (if (anchorBounds.top + h <= low) anchorBounds.top else anchorBounds.bottom - h).coerceIn(top + edge, (low - h).coerceAtLeast(top + edge))
        at = Offset(x.toFloat(), y.toFloat())
        val far = room.toFloat()
        from = Rect(
            (anchorBounds.left - x).toFloat().coerceIn(-far, w + far),
            (anchorBounds.top - y).toFloat().coerceIn(-far, h + far),
            (anchorBounds.right - x).toFloat().coerceIn(-far, w + far),
            (anchorBounds.bottom - y).toFloat().coerceIn(-far, h + far),
        )
        return IntOffset(x - room, y - room)
    }
}

private class Cut(private val r: Rect, private val corner: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Rounded(RoundRect(r, CornerRadius(corner)))
}

private fun <T> response(seconds: Float, damping: Float, near: T? = null) = spring(damping, (2 * PI.toFloat() / seconds).let { it * it }, near)

private class Pour {
    val open = Animatable(0f)
    val travel = Animatable(0f)
    val kick = Animatable(0f)
    val zoom = Animatable(1.305f)
    var left by mutableFloatStateOf(-1f)

    suspend fun pour() = coroutineScope {
        left = -1f
        launch { open.animateTo(1f, response(0.35f, 0.75f)) }
        launch { travel.animateTo(1f, response(0.2f, 1f)) }
        launch { kick.animateTo(0f, response(0.38f, 0.64f), 7f) }
        if (open.value < 0.05f) zoom.snapTo(1.305f)
        launch { zoom.animateTo(1f, response(0.61f, 0.75f)) }
    }

    suspend fun drain() = coroutineScope {
        left = open.value.coerceIn(0f, 1f)
        launch { travel.animateTo(0f, response(0.36f, 1f)) }
        launch { kick.animateTo(0f, response(0.335f, 0.81f)) }
        open.animateTo(0f, response(0.36f, 1f, 0.004f))
    }

    val shown: Float
        get() {
            val t = open.value.coerceIn(0f, 1f)
            return if (left < 0f) t else (left - (left - t) / 0.3f).coerceIn(0f, 1f)
        }
}

private class Flow(val panel: Rect, val corner: Float, val bud: Offset, val budRound: Float)

private fun Density.flow(pour: Pour, from: Rect, size: Size): Flow {
    val h = pour.open.value.coerceAtLeast(0f)
    val g = h.coerceAtMost(1f)
    val button = from.center
    val mid = Offset(size.width / 2, size.height / 2)
    val sx = if (mid.x < button.x) -1f else 1f
    val sy = if (mid.y < button.y) -1f else 1f
    val seed = 18.dp.toPx()
    val go = (mid - button) * 0.25f * pour.travel.value
    val w = seed + (size.width - seed) * h
    val tall = w / size.width * (size.width + (size.height - size.width) * h)
    val x = lerp(button.x + go.x - sx * seed / 2, mid.x - sx * size.width / 2, h) + sx * w / 2
    val y = lerp(button.y + go.y - sy * seed / 2, mid.y - sy * size.height / 2, h) + sy * tall / 2 + pour.kick.value * (mid.y - button.y)
    val panel = Rect(x - w / 2, y - tall / 2, x + w / 2, y + tall / 2)
    val round = (from.minDimension / 2).coerceIn(10.dp.toPx(), 24.dp.toPx())
    return Flow(panel, lerp(seed / 2, 32.dp.toPx(), g), button + go, round * (1f - 0.75f * g) * ((1f - g) / 0.2f).coerceAtMost(1f))
}

@Composable
fun GlassMenu(expanded: Boolean, onDismissRequest: () -> Unit, centered: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val pour = remember { Pour() }
    LaunchedEffect(expanded) { if (expanded) pour.pour() else if (pour.open.value != 0f) pour.drain() }
    val away by remember { derivedStateOf { pour.open.value == 0f } }
    if (!expanded && away) return
    val source = stage()
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val high = LocalWindowInfo.current.containerSize.height
    val spot = remember(density, high, centered) { with(density) { Spot(centered, ROOM.roundToPx(), 12.dp.roundToPx(), insets.getTop(this), insets.getBottom(this)) } }
    val tallest = with(density) { (high - insets.getTop(this) - insets.getBottom(this)).toDp() - 24.dp }
    Popup(spot, onDismissRequest, PopupProperties(focusable = expanded, clippingEnabled = false)) {
        val behind = rememberGraphicsLayer()
        val base = Mono.Elevated
        val leave by rememberUpdatedState(onDismissRequest)
        Box(Modifier.pointerInput(Unit) { detectTapGestures { leave() } }.padding(ROOM)) {
            Box(
                Modifier.pointerInput(Unit) { detectTapGestures {} }
                    .graphicsLayer {
                        alpha = (pour.open.value / 0.08f).coerceIn(0f, 1f)
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    }.drawBehind {
                        val f = flow(pour, spot.from, size)
                        pane(source, behind, spot.at, f.panel, f.corner, base, bud = f.bud, budRound = f.budRound, merge = 16.dp.toPx())
                    },
            ) {
                CompositionLocalProvider(LocalContentColor provides Mono.Text) { Quiet {
                    Box(
                        Modifier.graphicsLayer {
                            val f = flow(pour, spot.from, size)
                            clip = true
                            shape = Cut(f.panel, f.corner.coerceAtMost(f.panel.minDimension / 2))
                        },
                    ) {
                        Column(
                            Modifier.graphicsLayer {
                                val f = flow(pour, spot.from, size)
                                val up = spot.from.center.y > size.height / 2
                                val k = pour.zoom.value
                                transformOrigin = TransformOrigin(0.5f, if (up) 1f else 0f)
                                scaleX = k
                                scaleY = k
                                translationX = f.panel.center.x - size.width / 2
                                translationY = if (up) f.panel.bottom - size.height else f.panel.top
                                alpha = pour.shown
                                val haze = 7.dp.toPx() * (1f - pour.open.value.coerceIn(0f, 1f))
                                renderEffect = if (haze > 0.5f && glassSupported) BlurEffect(haze, haze, TileMode.Decal) else null
                            }.widthIn(if (centered) 168.dp else 250.dp, 312.dp).heightIn(max = tallest).width(IntrinsicSize.Max).verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
                            content = content,
                        )
                    }
                } }
            }
        }
    }
}

private val ROOM = 40.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    handle: Boolean = false,
    base: Color = Mono.Elevated,
    contentColor: Color = Mono.Text,
    deep: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val source = stage()
    val density = LocalDensity.current
    val high = LocalWindowInfo.current.containerSize.height
    val top = WindowInsets.safeDrawing.getTop(density)
    val tallest = with(density) { (high - top).toDp() } - 16.dp
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RectangleShape,
        containerColor = Color.Transparent,
        contentColor = contentColor,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(Modifier.padding(horizontal = 8.dp).padding(bottom = 8.dp).heightIn(max = tallest).fillMaxWidth().glassPane(source, 32.dp, base, deep).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
            if (handle) BottomSheetDefaults.DragHandle(Modifier.align(Alignment.CenterHorizontally))
            CompositionLocalProvider(LocalGlassSource provides null) { Quiet { content() } }
        }
    }
}

private fun Modifier.glassPane(source: GlassSource?, corner: Dp, base: Color, deep: Boolean): Modifier = composed {
    val behind = rememberGraphicsLayer()
    var at by remember { mutableStateOf(Offset.Zero) }
    onGloballyPositioned { at = it.positionInWindow() }.clip(RoundedCornerShape(corner)).drawBehind {
        pane(source, behind, at, Rect(Offset.Zero, size), corner.toPx().coerceAtMost(size.minDimension / 2), base, deep)
    }
}
