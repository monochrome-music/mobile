package st.monochrome.app.ui.player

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
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
    val position by mono.player.position.collectAsStateWithLifecycle(0L)
    val track = state.current ?: return
    val accent = LocalAccent.current
    var dx by remember { mutableFloatStateOf(0f) }
    var dy by remember { mutableFloatStateOf(0f) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val style = MonoStyle.player
    val minimal = style == PlayerStyle.Minimal
    val shape = if (style == PlayerStyle.Docked) RectangleShape else MonoStyle.shape(10.dp)

    Box(
        modifier.padding(horizontal = if (style == PlayerStyle.Docked) 0.dp else 8.dp).fillMaxWidth().height(if (minimal) 48.dp else 60.dp)
            .monoGlow(shape, accent).clip(shape)
            .background(accent.darken(0.78f))
            .pointerInput(rtl) {
                detectDragGestures(
                    onDragStart = { dx = 0f; dy = 0f },
                    onDragEnd = {
                        when {
                            dy < -60 && abs(dy) > abs(dx) -> onExpand()
                            (if (rtl) -dx else dx) < -120 -> mono.player.next()
                            (if (rtl) -dx else dx) > 120 -> mono.player.previous()
                        }
                    },
                ) { change, amount ->
                    change.consume()
                    dx += amount.x
                    dy += amount.y
                }
            }
            .clickable(onClick = onExpand),
    ) {
        Row(Modifier.fillMaxSize().padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(track.cover, Modifier.size(if (minimal) 34.dp else 44.dp), radius = 5.dp)
            Spacer(Modifier.width(if (minimal) 10.dp else 12.dp))
            AnimatedContent(
                track,
                transitionSpec = { (slideInHorizontally { it / 4 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 4 } + fadeOut()) },
                contentKey = { it.id },
                modifier = Modifier.weight(1f),
                label = "mini",
            ) { t ->
                Column {
                    Text(t.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val on = connect.remote?.let { connect.activeName?.let { n -> stringResource(R.string.connect_playing_on_device, n) } ?: stringResource(R.string.connect_playing_on_other_device) }
                    val sub = state.error?.let { stringResource(it) } ?: on ?: t.artistLine.takeIf { !minimal }
                    if (sub != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (t.explicit && state.error == null && on == null) ExplicitBadge()
                        Text(
                            sub,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.error != null) MaterialTheme.colorScheme.error else Color.White.copy(alpha = if (on != null) 0.9f else 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (connect.remote != null || connect.devices.size > 1) DevicesButton()
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (state.buffering && state.playWhenReady) CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.5f),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(36.dp),
                )
                IconButton(onClick = mono.player::toggle) {
                    PlayPauseIcon(state.playWhenReady, Color.White, Modifier.size(26.dp))
                }
            }
            IconButton(onClick = mono.player::next, enabled = state.hasNext) {
                Icon(Icons.Rounded.SkipNext, stringResource(R.string.player_next), tint = if (state.hasNext) Color.White else Mono.Faint, modifier = Modifier.size(28.dp))
            }
        }
        val fraction = if (state.durationMs > 0) (position.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
        Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp).fillMaxWidth().height(2.dp).background(Color.White.copy(alpha = 0.15f))) {
            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Color.White))
        }
    }
}
