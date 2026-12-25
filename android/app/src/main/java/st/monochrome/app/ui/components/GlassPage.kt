package st.monochrome.app.ui.components

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import st.monochrome.app.R
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.headingCase

private val Bar = 56.dp
private val Fade = 14.dp

@Composable
fun GlassTop() = Spacer(Modifier.statusBarsPadding().height(Bar))

private fun Modifier.frost(strength: () -> Float): Modifier = composed {
    val source = LocalGlassSource.current
    val base = Mono.Black
    if (source == null || !glassSupported) return@composed drawBehind {
        drawRect(Brush.verticalGradient(0f to base.copy(alpha = 0.94f), 0.7f to base.copy(alpha = 0.8f), 1f to base.copy(alpha = 0f)), alpha = strength())
    }
    val behind = rememberGraphicsLayer()
    var at by remember { mutableStateOf(Offset.Zero) }
    onGloballyPositioned { at = it.positionInRoot() }.drawBehind {
        val s = strength()
        if (s <= 0.01f) return@drawBehind
        val r = 10.dp.toPx()
        behind.renderEffect = BlurEffect(r, r, TileMode.Clamp)
        behind.compositingStrategy = CompositingStrategy.Offscreen
        behind.alpha = s
        val solid = (1f - (Fade * 2).toPx() / size.height).coerceIn(0f, 1f)
        behind.record {
            translate(source.at.x - at.x, source.at.y - at.y) { drawLayer(source.layer) }
            drawRect(Brush.verticalGradient(solid to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
        }
        drawLayer(behind)
        drawRect(Brush.verticalGradient(0f to base.copy(alpha = 0.7f), solid to base.copy(alpha = 0.45f), 1f to base.copy(alpha = 0f)), alpha = s)
    }
}

@Composable
private fun GlassStage(strength: () -> Float, slide: () -> Int, header: @Composable () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val source = rememberGlassSource()
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().glassSource(source).background(Mono.Black), content = content)
        CompositionLocalProvider(LocalGlassSource provides source) {
            Box(Modifier.fillMaxWidth().offset { IntOffset(0, slide()) }) {
                Box(Modifier.matchParentSize().frost(strength))
                Quiet(header)
            }
        }
    }
}

@Composable
fun GlassPage(
    title: String = "",
    onBack: (() -> Unit)? = LocalMono.current.back,
    scrolled: () -> Boolean = { true },
    actions: (@Composable () -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val past by rememberUpdatedState(scrolled)
    val on by remember { derivedStateOf { past() } }
    val shown = animateFloatAsState(if (on) 1f else 0f, spring(dampingRatio = 1f, stiffness = 500f), label = "header")
    val visible by remember { derivedStateOf { shown.value > 0.01f } }
    GlassStage({ shown.value }, { 0 }, {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(bottom = Fade).height(Bar).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                GlassBack(onBack)
                Spacer(Modifier.size(6.dp))
            }
            Box(Modifier.weight(1f).padding(end = 8.dp)) {
                if (visible && title.isNotBlank()) Box(
                    Modifier.graphicsLayer {
                        alpha = shown.value
                        val k = 0.92f + 0.08f * shown.value
                        scaleX = k
                        scaleY = k
                    }.height(44.dp).glass(CircleShape).padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(headingCase(title), style = MaterialTheme.typography.titleMedium, color = Mono.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                }
            }
            actions?.invoke()
        }
    }, content)
}

class GlassAction(val icon: ImageVector, val label: String, val onClick: () -> Unit)

@Composable
fun GlassActions(vararg actions: GlassAction) = GlassTabs(actions.size, -1, { actions[it].onClick() }, Modifier.size(48.dp * actions.size + 8.dp, 44.dp), buttons = true) {
    Icon(actions[it].icon, actions[it].label, tint = Mono.Text)
}

@Composable
fun GlassButton(icon: ImageVector, label: String, onClick: () -> Unit) = Box(Modifier.size(44.dp).glassButton(onClick = onClick), contentAlignment = Alignment.Center) {
    Icon(icon, label, tint = Mono.Text)
}

@Composable
private fun GlassBack(onClick: () -> Unit) = GlassButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back), onClick)

@Composable
fun GlassShelf(
    reset: Any?,
    top: @Composable ColumnScope.() -> Unit,
    bar: @Composable ColumnScope.() -> Unit,
    content: @Composable BoxScope.(PaddingValues) -> Unit,
) {
    val density = LocalDensity.current
    var tall by rememberSaveable { mutableIntStateOf(with(density) { 160.dp.roundToPx() }) }
    var limit by remember { mutableIntStateOf(0) }
    var fold by remember { mutableFloatStateOf(0f) }
    val follow = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                fold = (fold + consumed.y).coerceIn(-limit.toFloat(), 0f)
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(reset) { if (fold != 0f) animate(fold, 0f, animationSpec = spring(dampingRatio = 1f, stiffness = 400f)) { v, _ -> fold = v } }
    GlassStage({ 1f }, { fold.roundToInt() }, {
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(bottom = Fade).onSizeChanged { tall = it.height }) {
            Column(
                Modifier.fillMaxWidth().onSizeChanged { limit = it.height }.graphicsLayer {
                    alpha = if (limit == 0) 1f else (1f + fold / limit * 1.6f).coerceIn(0f, 1f)
                },
                content = top,
            )
            bar()
        }
    }) {
        val status = WindowInsets.statusBars
        Box(Modifier.fillMaxSize().nestedScroll(follow)) { content(PaddingValues(top = with(density) { (tall + status.getTop(density)).toDp() })) }
    }
}
