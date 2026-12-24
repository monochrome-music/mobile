package st.monochrome.app.ui.components

import android.os.Build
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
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

val LocalGlassSource = staticCompositionLocalOf<GraphicsLayer?> { null }

val glassSupported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && MonoStyle.blur

fun Modifier.glassSource(layer: GraphicsLayer): Modifier = if (!glassSupported) this else drawWithContent {
    layer.record { this@drawWithContent.drawContent() }
    drawLayer(layer)
}

fun Modifier.glass(shape: Shape): Modifier = composed {
    val source = LocalGlassSource.current
    if (source == null || !glassSupported) return@composed clip(shape).background(Mono.Elevated)
    val blurred = rememberGraphicsLayer()
    var at by remember { mutableStateOf(Offset.Zero) }
    val tint = Mono.Elevated.copy(alpha = 0.72f)
    onGloballyPositioned { at = it.positionInRoot() }.clip(shape).drawBehind {
        val r = 22.dp.toPx()
        blurred.renderEffect = BlurEffect(r, r, TileMode.Clamp)
        blurred.record { translate(-at.x, -at.y) { drawLayer(source) } }
        drawLayer(blurred)
        drawRect(tint)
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
