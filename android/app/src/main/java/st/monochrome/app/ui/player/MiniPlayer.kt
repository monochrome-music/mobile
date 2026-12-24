package st.monochrome.app.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import st.monochrome.app.ui.components.PressButton
import st.monochrome.app.ui.components.glass
import st.monochrome.app.ui.components.glassTouch
import st.monochrome.app.ui.components.rememberGlassTouch
import st.monochrome.app.ui.components.swell
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import st.monochrome.app.R
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.cover
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.ExplicitBadge
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono
import st.monochrome.app.ui.theme.MonoStyle
import st.monochrome.app.ui.theme.PlayerStyle
import st.monochrome.app.ui.theme.monoGlow
import androidx.compose.ui.graphics.RectangleShape
import st.monochrome.app.ui.theme.darken

@Composable
fun MiniPlayer(onExpand: () -> Unit, modifier: Modifier = Modifier) {
    val mono = LocalMono.current
    val state by mono.player.state.collectAsStateWithLifecycle()
    val connect by mono.player.connect.status.collectAsStateWithLifecycle()
    val track = state.current ?: return
    val accent = LocalAccent.current
    val scope = rememberCoroutineScope()
    val drag = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val style = MonoStyle.player
    val minimal = style == PlayerStyle.Minimal
    val glass = style == PlayerStyle.Floating
    val shape = when (style) {
        PlayerStyle.Docked -> RectangleShape
        PlayerStyle.Minimal -> MonoStyle.shape(8.dp)
        PlayerStyle.Floating -> CircleShape
    }
    val color = if (glass) Mono.Text else Color.White
    val muted = if (glass) Mono.Muted else Color.White.copy(alpha = 0.7f)
    val expand by rememberUpdatedState(onExpand)
    val touch = rememberGlassTouch()
    val side = when (style) {
        PlayerStyle.Docked -> 0.dp
        PlayerStyle.Minimal -> 16.dp
        PlayerStyle.Floating -> 20.dp
    }

    Box(
        modifier.padding(horizontal = side).fillMaxWidth().height(if (glass) 50.dp else if (minimal) 46.dp else 60.dp)
            .offset { IntOffset((drag.value.x * 0.25f).roundToInt(), (minOf(0f, drag.value.y) * 0.25f).roundToInt()) }
            .monoGlow(shape, accent)
            .then(if (glass) Modifier.swell(touch).glassTouch(touch).glass(shape, touch) else Modifier.clip(shape).background(accent.darken(0.78f)))
            .pointerInput(rtl) {
                var total = Offset.Zero
                fun settle() = scope.launch { drag.animateTo(Offset.Zero, spring(dampingRatio = 0.8f, stiffness = 500f)) }
                detectDragGestures(
                    onDragStart = { total = Offset.Zero },
                    onDragCancel = { settle() },
                    onDragEnd = {
                        val dx = if (rtl) -total.x else total.x
                        when {
                            total.y < -40.dp.toPx() && abs(total.y) > abs(total.x) -> expand()
                            dx < -100.dp.toPx() -> mono.player.next()
                            dx > 100.dp.toPx() -> mono.player.previous()
                        }
                        settle()
                    },
                ) { change, amount ->
                    change.consume()
                    total += amount
                    scope.launch { drag.snapTo(total) }
                }
            }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onExpand),
    ) {
        Row(Modifier.fillMaxSize().padding(start = if (glass) 10.dp else 8.dp, end = if (glass) 8.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(track.cover, Modifier.size(if (glass) 34.dp else if (minimal) 32.dp else 44.dp), radius = if (glass) 6.dp else 5.dp)
            Spacer(Modifier.width(if (glass || minimal) 10.dp else 12.dp))
            AnimatedContent(
                track,
                transitionSpec = {
                    if (glass) fadeIn() togetherWith fadeOut()
                    else (slideInHorizontally { it / 4 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 4 } + fadeOut())
                },
                contentKey = { it.id },
                modifier = Modifier.weight(1f),
                label = "mini",
            ) { t ->
                Column(Modifier.fillMaxWidth()) {
                    Text(t.title, style = MaterialTheme.typography.titleSmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val on = connect.remote?.let { connect.activeName?.let { n -> stringResource(R.string.connect_playing_on_device, n) } ?: stringResource(R.string.connect_playing_on_other_device) }
                    val sub = state.error?.let { stringResource(it) } ?: on ?: t.artistLine.takeIf { !minimal }
                    if (sub != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (t.explicit && state.error == null && on == null) ExplicitBadge()
                        Text(
                            sub,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.error != null) MaterialTheme.colorScheme.error else if (on != null) color.copy(alpha = 0.9f) else muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            val button = if (glass || minimal) 42.dp else 48.dp
            if (connect.remote != null || connect.devices.size > 1) DevicesButton(color, button)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row {
                    PressButton(onClick = mono.player::toggle, size = button) {
                        if (state.buffering && state.playWhenReady) CircularProgressIndicator(
                            color = color.copy(alpha = 0.5f),
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(if (glass) 30.dp else 36.dp),
                        )
                        PlayPauseIcon(state.playWhenReady, color, Modifier.size(if (glass || minimal) 22.dp else 26.dp))
                    }
                    PressButton(onClick = mono.player::next, enabled = state.hasNext, size = button) {
                        Icon(Icons.Rounded.FastForward, stringResource(R.string.player_next), tint = if (state.hasNext) color else Mono.Faint, modifier = Modifier.size(if (glass || minimal) 26.dp else 30.dp))
                    }
                }
            }
        }
        if (!glass) MiniProgress(Modifier.align(Alignment.BottomStart))
    }
}

@Composable
private fun MiniProgress(modifier: Modifier) {
    val mono = LocalMono.current
    val state by mono.player.state.collectAsStateWithLifecycle()
    val position by mono.player.position.collectAsStateWithLifecycle(0L)
    val fraction = if (state.durationMs > 0) (position.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
    Box(modifier.padding(horizontal = 10.dp).fillMaxWidth().height(2.dp).background(Color.White.copy(alpha = 0.15f))) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Color.White))
    }
}
