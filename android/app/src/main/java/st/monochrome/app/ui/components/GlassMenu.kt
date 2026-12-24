package st.monochrome.app.ui.components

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
import androidx.compose.ui.geometry.lerp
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

private fun DrawScope.pane(source: GlassSource?, behind: GraphicsLayer, at: Offset, r: Rect, corner: Float, base: Color, deep: Boolean = false) {
    if (source == null || r.width < 1f || r.height < 1f) return drawRect(base, r.topLeft, r.size)
    source.tick
    val light = base.luminance() > 0.5f
    val lens = lens()
    val soft = 22.dp.toPx()
    behind.renderEffect = lens?.effect(r.size, density, base, light, 9.dp.toPx(), if (deep) 0.72f else 0.5f, if (deep) 0.93f else 0.78f, 30.dp.toPx(), 1f, 1.15f, null, corner) ?: BlurEffect(soft, soft, TileMode.Clamp)
    behind.record(size = IntSize(r.width.roundToInt().coerceAtLeast(1), r.height.roundToInt().coerceAtLeast(1))) {
        translate(source.at.x - at.x - r.left, source.at.y - at.y - r.top) { drawLayer(source.layer) }
    }
    translate(r.left, r.top) { drawLayer(behind) }
    if (lens == null) drawRect(base.copy(alpha = if (deep) 0.88f else 0.76f), r.topLeft, r.size)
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

@Composable
fun GlassMenu(expanded: Boolean, onDismissRequest: () -> Unit, centered: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val grown = remember { Animatable(0f) }
    LaunchedEffect(expanded) {
        if (expanded) grown.animateTo(1f, spring(0.78f, 360f)) else grown.animateTo(0f, spring(1f, 900f, 0.005f))
    }
    val away by remember { derivedStateOf { grown.value == 0f } }
    if (!expanded && away) return
    val source = stage()
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val high = LocalWindowInfo.current.containerSize.height
    val spot = remember(density, high, centered) { with(density) { Spot(centered, 18.dp.roundToPx(), 12.dp.roundToPx(), insets.getTop(this), insets.getBottom(this)) } }
    val tallest = with(density) { (high - insets.getTop(this) - insets.getBottom(this)).toDp() - 24.dp }
    Popup(spot, onDismissRequest, PopupProperties(focusable = true, clippingEnabled = false)) {
        val behind = rememberGraphicsLayer()
        val base = Mono.Elevated
        val touch = rememberGlassTouch()
        val shape = { size: Size, density: Density ->
            val t = grown.value
            val full = Rect(Offset.Zero, size)
            val r = lerpFree(spot.from, full, t)
            val start = minOf(spot.from.minDimension / 2, with(density) { 24.dp.toPx() })
            r to (start + (with(density) { 26.dp.toPx() } - start) * t.coerceIn(0f, 1f)).coerceAtMost(r.minDimension / 2)
        }
        Box(
            Modifier.padding(18.dp).swell(touch, 6.dp, 0.03f).glassTouch(touch, scrolls = true).graphicsLayer {
                val (r, corner) = shape(size, this)
                clip = true
                this.shape = Cut(r, corner)
                alpha = (grown.value / 0.12f).coerceIn(0f, 1f)
            }.drawBehind {
                val (r, corner) = shape(size, this)
                pane(source, behind, spot.at, r, corner, base)
                glow(touch, base.luminance() > 0.5f)
            },
        ) {
            CompositionLocalProvider(LocalContentColor provides Mono.Text) {
                Column(
                    Modifier.graphicsLayer {
                        val (r, _) = shape(size, this)
                        val k = r.width / size.width.coerceAtLeast(1f)
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = k
                        scaleY = k
                        translationX = r.left
                        translationY = r.top
                        alpha = ((grown.value - 0.25f) / 0.5f).coerceIn(0f, 1f)
                    }.widthIn(168.dp, 300.dp).heightIn(max = tallest).width(IntrinsicSize.Max).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    content = content,
                )
            }
        }
    }
}

private fun lerpFree(a: Rect, b: Rect, t: Float) = Rect(lerp(a.topLeft, b.topLeft, t), lerp(a.bottomRight, b.bottomRight, t))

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
            CompositionLocalProvider(LocalGlassSource provides null) { content() }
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
