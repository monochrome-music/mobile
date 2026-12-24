package st.monochrome.app.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import st.monochrome.app.ui.components.PressButton
import st.monochrome.app.data.cover
import st.monochrome.app.data.labelRes
import st.monochrome.app.ui.theme.monoShadow
import st.monochrome.app.ui.theme.MonoStyle
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import st.monochrome.app.data.Track
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.byId
import st.monochrome.app.data.done
import st.monochrome.app.data.label
import st.monochrome.app.data.likedIds
import st.monochrome.app.data.param
import st.monochrome.app.playback.PlayerState
import st.monochrome.app.playback.QueueSource
import st.monochrome.app.ui.LocalMono
import android.content.res.Resources
import androidx.compose.ui.platform.LocalResources
import java.text.NumberFormat
import st.monochrome.app.R
import st.monochrome.core.SourceChoice
import st.monochrome.core.StreamProbe
import st.monochrome.app.ui.mix.RadioLoadingLabel
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.ExplicitBadge
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.darken

private enum class Panel { Art, Lyrics, Queue }

private val SharedSpring = BoundsTransform { _, _ -> spring(dampingRatio = 0.86f, stiffness = 340f) }

@OptIn(ExperimentalSharedTransitionApi::class)
private class Shared(val transition: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Modifier.shared(s: Shared, key: String, radius: androidx.compose.ui.unit.Dp? = null): Modifier = with(s.transition) {
    val m = this@shared
    if (radius != null) m.sharedElement(
        rememberSharedContentState(key),
        s.visibility,
        boundsTransform = SharedSpring,
        clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(radius)),
    ) else m.sharedElement(rememberSharedContentState(key), s.visibility, boundsTransform = SharedSpring)
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Modifier.sharedText(s: Shared, key: String): Modifier = with(s.transition) {
    this@sharedText.sharedBounds(
        rememberSharedContentState(key),
        s.visibility,
        boundsTransform = SharedSpring,
        enter = fadeIn(tween(160)),
        exit = fadeOut(tween(160)),
        resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.FillHeight, Alignment.CenterStart),
    )
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun FullPlayer(onCollapse: () -> Unit) {
    val mono = LocalMono.current
    val state by mono.player.state.collectAsStateWithLifecycle()
    val track = state.current ?: return
    val accent = LocalAccent.current
    var panel by rememberSaveable { mutableStateOf(Panel.Art) }
    val scope = rememberCoroutineScope()
    val drag = remember { Animatable(0f) }
    val dismissPx = with(LocalDensity.current) { 160.dp.toPx() }

    BackHandler { if (panel != Panel.Art) panel = Panel.Art else onCollapse() }
    LaunchedEffect(track.id) { runCatching { mono.container.lyrics.get(track) } }

    Box(
        Modifier.fillMaxSize()
            .offset { IntOffset(0, drag.value.roundToInt()) }
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { d -> scope.launch { drag.snapTo((drag.value + d).coerceAtLeast(0f)) } },
                enabled = panel == Panel.Art,
                onDragStopped = { v ->
                    if (drag.value > dismissPx || v > 2200f) onCollapse()
                    else drag.animateTo(0f, spring(stiffness = 500f))
                },
            )
            .graphicsLayer {
                val r = (drag.value / 24.dp.toPx()).coerceIn(0f, 1f) * 28.dp.toPx()
                clip = r > 0f
                shape = RoundedCornerShape(topStart = r, topEnd = r)
            }
            .background(Color.Black),
    ) {
        AnimatedBackdrop(track.cover, accent, state.isPlaying)
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            TopBar(track, state, onCollapse)
            SharedTransitionLayout(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(
                    panel,
                    transitionSpec = {
                        val toArt = targetState == Panel.Art
                        val enter = fadeIn(tween(260, delayMillis = 70)) +
                            if (toArt) scaleIn(tween(320), initialScale = 0.97f) else slideInVertically(spring(dampingRatio = 0.9f, stiffness = 300f)) { it / 14 }
                        val exit = fadeOut(tween(110)) +
                            if (toArt) slideOutVertically(tween(180)) { it / 20 } else scaleOut(tween(180), targetScale = 0.98f)
                        (enter togetherWith exit).using(SizeTransform(clip = false))
                    },
                    label = "panel",
                ) { p ->
                    val s = Shared(this@SharedTransitionLayout, this)
                    when (p) {
                        Panel.Art -> Column(Modifier.fillMaxSize()) {
                            ArtPanel(track, state, s, Modifier.weight(1f))
                            TitleRow(track, s)
                        }
                        Panel.Lyrics -> Column(Modifier.fillMaxSize()) {
                            CompactHeader(track, s)
                            LyricsPanel(track, Modifier.weight(1f))
                        }
                        Panel.Queue -> Column(Modifier.fillMaxSize()) {
                            CompactHeader(track, s)
                            QueuePanel(Modifier.weight(1f))
                        }
                    }
                }
            }
            RemoteBanner()
            Progress()
            Controls()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToggleIcon(LyricsBubble, stringResource(R.string.player_lyrics), panel == Panel.Lyrics) {
                    panel = if (panel == Panel.Lyrics) Panel.Art else Panel.Lyrics
                }
                Spacer(Modifier.weight(1f))
                PlaybackQuickControls()
                Spacer(Modifier.weight(1f))
                DevicesButton()
                ToggleIcon(Icons.AutoMirrored.Rounded.FormatListBulleted, stringResource(R.string.player_queue), panel == Panel.Queue) {
                    panel = if (panel == Panel.Queue) Panel.Art else Panel.Queue
                }
            }
        }
    }
}

@Composable
private fun TopBar(track: Track, state: PlayerState, onCollapse: () -> Unit) {
    val mono = LocalMono.current
    val radio by mono.container.radio.state.collectAsStateWithLifecycle()
    val radioLoading by mono.container.radio.loading.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        PressButton(onClick = onCollapse, pressed = 0.88f, circle = GlassCircle) {
            Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.player_close), tint = Color.White, modifier = Modifier.size(30.dp))
        }
        Column(
            Modifier.weight(1f).clickable(enabled = track.albumId != null) {
                onCollapse()
                mono.openAlbumOf(track)
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.player_playing_from), style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.6f))
            Text(
                when (state.currentSource) {
                    QueueSource.Auto -> radio?.name ?: stringResource(R.string.queue_autoplay)
                    QueueSource.Queue -> stringResource(R.string.player_your_queue)
                    QueueSource.Context -> state.currentFrom ?: track.albumTitle ?: track.artistLine
                },
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (radioLoading) RadioLoadingLabel()
        }
        PressButton(onClick = { mono.showTrackMenu(track) }, pressed = 0.88f, circle = GlassCircle) {
            Icon(Icons.Rounded.MoreHoriz, stringResource(R.string.action_more), tint = Color.White)
        }
    }
}

@Composable
private fun ArtPanel(track: Track, state: PlayerState, s: Shared, modifier: Modifier = Modifier) {
    val mono = LocalMono.current
    val scale = animateFloatAsState(if (state.playWhenReady) 1f else 0.86f, spring(dampingRatio = 0.6f, stiffness = 220f, visibilityThreshold = 0.0005f), label = "art")
    val offset = remember { Animatable(0f, visibilityThreshold = 0.5f) }
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Track?>(null) }
    var swiped by remember { mutableStateOf(false) }
    LaunchedEffect(track.id) { if (pending?.id == track.id) pending = null }
    LaunchedEffect(pending) {
        if (pending != null) {
            delay(1500)
            pending = null
        } else {
            delay(100)
            swiped = false
        }
    }
    val shown = pending ?: track
    val prev = if (pending == null) state.previous else null
    val next = if (pending == null) state.next else null
    val latestPrev by rememberUpdatedState(prev)
    val latestNext by rememberUpdatedState(next)
    val density = LocalDensity.current
    val gap = with(density) { 24.dp.toPx() }
    val dir = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 28.dp), contentAlignment = Alignment.Center) {
        val side = with(density) { minOf(maxWidth, maxHeight).toPx() }
        val stride = side + gap
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f)
                .pointerInput(dir) {
                    val tracker = VelocityTracker()
                    detectHorizontalDragGestures(
                        onDragStart = { tracker.resetTracking() },
                        onDragEnd = {
                            val v = tracker.calculateVelocity().x
                            val x = offset.value
                            val goNext = latestNext != null && (x * dir < -stride * 0.28f || (v * dir < -900f && x * dir < 0))
                            val goPrev = latestPrev != null && (x * dir > stride * 0.28f || (v * dir > 900f && x * dir > 0))
                            scope.launch {
                                when {
                                    goNext -> {
                                        val t = latestNext
                                        offset.animateTo(-stride * dir, spring(dampingRatio = 1f, stiffness = 700f), v)
                                        swiped = true
                                        pending = t
                                        offset.snapTo(0f)
                                        mono.player.skipNextItem()
                                    }
                                    goPrev -> {
                                        val t = latestPrev
                                        offset.animateTo(stride * dir, spring(dampingRatio = 1f, stiffness = 700f), v)
                                        swiped = true
                                        pending = t
                                        offset.snapTo(0f)
                                        mono.player.skipPreviousItem()
                                    }
                                    else -> offset.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 420f), v)
                                }
                            }
                        },
                        onDragCancel = { scope.launch { offset.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 420f)) } },
                    ) { change, amount ->
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val x = offset.value
                        val blocked = ((x + amount) * dir > 0 && latestPrev == null) || ((x + amount) * dir < 0 && latestNext == null)
                        scope.launch { offset.snapTo(x + if (blocked) amount * 0.3f else amount) }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (prev != null) Neighbor(prev, scale, { offset.value != 0f }) { offset.value - stride * dir }
            if (next != null) Neighbor(next, scale, { offset.value != 0f }) { offset.value + stride * dir }
            Box(
                Modifier
                    .graphicsLayer { translationX = offset.value }
                    .scaledSquare(scale)
                    .shared(s, "art", artRadius)
                    .monoShadow(28.dp, artShape),
            ) {
                AnimatedContent(
                    shown,
                    contentKey = { it.id },
                    transitionSpec = {
                        if (swiped) EnterTransition.None togetherWith ExitTransition.None
                        else fadeIn(tween(300)) togetherWith fadeOut(tween(300))
                    },
                    label = "art",
                ) { t ->
                    Artwork(t.cover, Modifier.fillMaxSize(), shape = artShape)
                }
            }
        }
    }
}

private val GlassCircle = Color.White.copy(alpha = 0.12f)

private val artRadius get() = MonoStyle.playerArtRadius(10.dp)
private val artShape get() = RoundedCornerShape(artRadius)

private fun Modifier.scaledSquare(scale: State<Float>): Modifier = layout { measurable, constraints ->
    val full = minOf(constraints.maxWidth, constraints.maxHeight)
    val size = (full * scale.value).roundToInt().coerceAtLeast(1)
    val p = measurable.measure(Constraints.fixed(size, size))
    layout(size, size) { p.place(0, 0) }
}

@Composable
private fun Neighbor(track: Track, scale: State<Float>, visible: () -> Boolean, x: () -> Float) {
    Box(
        Modifier
            .graphicsLayer {
                translationX = x()
                alpha = if (visible()) 1f else 0f
            }
            .scaledSquare(scale)
            .monoShadow(20.dp, artShape),
    ) {
        Artwork(track.cover, Modifier.fillMaxSize(), shape = artShape)
    }
}

@Composable
private fun CompactHeader(track: Track, s: Shared) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(track.cover, Modifier.size(52.dp).shared(s, "art", 6.dp), radius = 6.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.sharedText(s, "title"))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (track.explicit) ExplicitBadge()
                Text(track.artistLine, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.65f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.sharedText(s, "artist"))
            }
        }
        LikeButton(track, Modifier.shared(s, "like"))
    }
}

@Composable
private fun TitleRow(track: Track, s: Shared) {
    val mono = LocalMono.current
    Row(Modifier.fillMaxWidth().padding(start = 28.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                modifier = Modifier.sharedText(s, "title").basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 2500),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (track.explicit) ExplicitBadge()
                val downloads by mono.downloads.state.collectAsStateWithLifecycle()
                if (downloads.byId[track.id]?.done == true) Icon(
                    Icons.Rounded.DownloadForOffline,
                    stringResource(R.string.player_downloaded),
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.padding(end = 5.dp).size(16.dp),
                )
                Text(
                    track.artistLine,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.sharedText(s, "artist").clickable(enabled = track.artists.any { it.id.isNotEmpty() }) { mono.openArtistOf(track) },
                )
            }
        }
        LikeButton(track, Modifier.shared(s, "like"))
    }
}

@Composable
private fun LikeButton(track: Track, modifier: Modifier = Modifier) {
    val mono = LocalMono.current
    val lib by mono.library.state.collectAsStateWithLifecycle()
    val liked = track.id in lib.likedIds
    val pop by animateFloatAsState(if (liked) 1f else 0.9f, spring(dampingRatio = 0.35f, stiffness = 600f), label = "like")
    PressButton(onClick = { mono.library.toggleLike(track) }, modifier = modifier) {
        Icon(
            if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            stringResource(if (liked) R.string.player_unlike else R.string.player_like),
            tint = if (liked) Color.White else Color.White.copy(alpha = 0.7f),
            modifier = Modifier.size(26.dp).scale(pop),
        )
    }
}

@Composable
private fun Progress() {
    val mono = LocalMono.current
    val state by mono.player.state.collectAsStateWithLifecycle()
    val position by mono.player.position.collectAsStateWithLifecycle(mono.player.positionNow())
    val buffered = remember(position) { mono.player.bufferedNow() }
    SeekBar(
        position = position,
        buffered = buffered,
        duration = state.durationMs,
        onSeek = mono.player::seekTo,
        modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
    ) {
        state.current?.let { t ->
            val downloads by mono.downloads.state.collectAsStateWithLifecycle()
            val d = downloads.byId[t.id]?.takeIf { it.done }
            val local by produceState<StreamProbe?>(null, d?.path) {
                val path = d?.path ?: return@produceState
                value = withContext(Dispatchers.IO) { runCatching { st.monochrome.core.probeFile(path) }.getOrNull() }
            }
            if (d == null) QualityBadge(t.id, state.isPlaying)
            else Box(Modifier.clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.12f)).padding(horizontal = 7.dp, vertical = 3.dp)) {
                Text(
                    local?.takeIf { d.lossless && it.lossless }?.let { badgeLabel(it, LocalResources.current) } ?: if (d.lossless) "FLAC" else listOfNotNull(d.format.uppercase().ifEmpty { null }, d.bitrate?.toString()).joinToString(" ").ifEmpty { stringResource(R.string.player_offline_badge) },
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.8f),
                )
            }
        }
    }
}

@Composable
private fun QualityBadge(trackId: String, playing: Boolean) {
    val mono = LocalMono.current
    val resolver = mono.container.resolver
    val q = mono.player.state.collectAsStateWithLifecycle().value.quality ?: mono.container.streaming.current.collectAsStateWithLifecycle().value.param
    val sources by resolver.sources.collectAsStateWithLifecycle()
    val info by produceState(resolver.info(trackId, q), trackId, playing, q, sources) {
        value = null
        repeat(20) {
            value = resolver.info(trackId, q)
            if (value != null) return@produceState
            delay(500)
        }
    }
    val saved = remember(trackId, q, sources) { resolver.saved(trackId, q) }
    val probe by produceState(info?.let(resolver::probed) ?: saved, info, sources) {
        val i = info ?: run {
            value = saved
            return@produceState
        }
        val p = resolver.probed(i) ?: withContext(Dispatchers.IO) { resolver.probe(i) }
        if (p != null) {
            value = p
            resolver.save(trackId, q, p)
        }
    }
    if (info == null && probe == null) return
    val current = info
    val shown = remember(trackId, q) { MutableTransitionState(false) }
    var closedAt by remember { mutableLongStateOf(0L) }
    val open = shown.targetState
    val label = probe?.let { badgeLabel(it, LocalResources.current) } ?: if (current?.lossless == true) "FLAC" else current?.bitrate?.let { "${current.format.uppercase()} $it" } ?: "…"
    val chip by animateFloatAsState(if (open) 0.24f else 0.12f, tween(220), label = "chip")
    Box {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.8f),
            modifier = Modifier.clip(RoundedCornerShape(4.dp))
                .background(Color.White.copy(alpha = chip))
                .clickable {
                    if (System.currentTimeMillis() - closedAt > 300) shown.targetState = !shown.targetState
                }
                .padding(horizontal = 7.dp, vertical = 3.dp),
        )
        if (shown.currentState || shown.targetState) Popup(
            alignment = Alignment.BottomCenter,
            offset = with(LocalDensity.current) { IntOffset(0, -30.dp.roundToPx()) },
            onDismissRequest = {
                if (shown.targetState) closedAt = System.currentTimeMillis()
                shown.targetState = false
            },
            properties = PopupProperties(focusable = true),
        ) {
            val res = LocalResources.current
            val rows = probe?.let { probeRows(it, current?.excluded ?: 0, current?.choice, res) } ?: listOf(
                stringResource(R.string.player_quality_source) to stringResource(R.string.player_quality_auto),
                stringResource(R.string.player_quality_format) to stringResource(R.string.player_quality_checking),
            )
            AnimatedVisibility(
                visibleState = shown,
                enter = fadeIn(tween(180)) + scaleIn(spring(0.72f, 520f), initialScale = 0.82f, transformOrigin = TransformOrigin(0.5f, 1f)) +
                    slideInVertically(spring(0.8f, 420f)) { it / 6 },
                exit = fadeOut(tween(140)) + scaleOut(tween(160), targetScale = 0.9f, transformOrigin = TransformOrigin(0.5f, 1f)) +
                    slideOutVertically(tween(160)) { it / 10 },
            ) {
                Column(
                    Modifier.padding(16.dp).width(230.dp).shadow(16.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
                        .background(Color(0xF01A1A1A)).padding(horizontal = 14.dp, vertical = 10.dp)
                        .animateContentSize(spring(0.9f, 400f)),
                ) {
                    rows.forEachIndexed { i, (k, v) ->
                        val t = transition
                        val a by t.animateFloat({ tween(200, delayMillis = if (targetState == EnterExitState.Visible) 40 + i * 28 else 0) }, label = "r$i") {
                            if (it == EnterExitState.Visible) 1f else 0f
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp).graphicsLayer {
                                alpha = a
                                translationY = (1f - a) * 10f
                            },
                        ) {
                            Text(k, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.55f), modifier = Modifier.weight(1f))
                            Text(v, style = MaterialTheme.typography.bodySmall, color = Color.White)
                        }
                    }
                }
            }
        }
    }
}

private fun badgeLabel(p: StreamProbe, res: Resources): String {
    if (p.codec == "flac" || p.lossless || p.codec.isNotEmpty()) return p.label
    val name = res.getString(R.string.player_quality_lossy_codec)
    return p.bitrateKbps?.let { "$name $it" } ?: name
}

private fun probeRows(p: StreamProbe, excluded: Int, choice: SourceChoice?, res: Resources): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>()
    val number = NumberFormat.getNumberInstance(res.configuration.locales[0]).apply { maximumFractionDigits = 1 }
    out += res.getString(R.string.player_quality_source) to res.getString(choice?.labelRes ?: R.string.player_quality_auto)
    if (p.codec == "flac" || p.lossless) {
        out += res.getString(R.string.player_quality_format) to res.getString(R.string.player_quality_flac_lossless)
        p.bitDepth?.let { out += res.getString(R.string.player_quality_bit_depth) to res.getString(R.string.player_quality_bit_depth_value, it) }
        p.sampleRateHz?.let { out += res.getString(R.string.player_quality_sample_rate) to res.getString(R.string.player_quality_khz, number.format(it / 1000.0)) }
    } else {
        val codec = when {
            p.codec.contains("aac") || p.codec.contains("mp4") -> "AAC"
            p.codec.isEmpty() -> res.getString(R.string.player_quality_lossy_codec)
            else -> p.codec.uppercase()
        }
        out += res.getString(R.string.player_quality_format) to res.getString(R.string.player_quality_lossy, codec)
        p.bitrateKbps?.let { out += res.getString(R.string.player_quality_bitrate) to res.getString(R.string.player_quality_kbps, it) }
    }
    p.channels?.let { c ->
        out += res.getString(R.string.player_quality_channels) to when (c) {
            2 -> res.getString(R.string.player_quality_stereo)
            1 -> res.getString(R.string.player_quality_mono)
            else -> number.format(c)
        }
    }
    if (excluded > 0) out += res.getString(R.string.player_quality_note) to res.getQuantityString(R.plurals.player_quality_switched, excluded, excluded)
    return out
}

@Composable
private fun Controls() {
    val mono = LocalMono.current
    val state by mono.player.state.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToggleIcon(Icons.Rounded.Shuffle, stringResource(R.string.action_shuffle), state.shuffle, onClick = mono.player::toggleShuffle)
            PressButton(onClick = mono.player::previous, size = 60.dp) {
                Icon(Icons.Rounded.FastRewind, stringResource(R.string.player_previous), tint = Color.White, modifier = Modifier.size(44.dp))
            }
            val press = remember { MutableInteractionSource() }
            val pressed by press.collectIsPressedAsState()
            val squish = animateFloatAsState(if (pressed) 0.9f else 1f, spring(dampingRatio = 0.55f, stiffness = 600f), label = "sq")
            val loading = animateFloatAsState(if (state.buffering && state.playWhenReady) 1f else 0f, tween(250), label = "ld")
            Box(
                Modifier.size(76.dp)
                    .graphicsLayer {
                        scaleX = squish.value
                        scaleY = squish.value
                    }
                    .clip(CircleShape).background(Color.White)
                    .clickable(press, null, onClick = mono.player::toggle),
                contentAlignment = Alignment.Center,
            ) {
                if (loading.value > 0f) CircularProgressIndicator(
                    color = Color.Black.copy(alpha = 0.25f),
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(70.dp).graphicsLayer { alpha = loading.value },
                )
                PlayPauseIcon(state.playWhenReady, Color.Black, Modifier.size(38.dp))
            }
            PressButton(onClick = mono.player::next, enabled = state.hasNext, size = 60.dp) {
                Icon(Icons.Rounded.FastForward, stringResource(R.string.player_next), tint = if (state.hasNext) Color.White else Color.White.copy(alpha = 0.3f), modifier = Modifier.size(44.dp))
            }
            ToggleIcon(
                if (state.repeat == androidx.media3.common.Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                stringResource(R.string.player_repeat),
                state.repeat != androidx.media3.common.Player.REPEAT_MODE_OFF,
                onClick = mono.player::cycleRepeat,
            )
        }
    }
    state.error?.let { stringResource(it) }?.let {
        Text(
            stringResource(R.string.player_error_retry, it),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, start = 28.dp, end = 28.dp),
        )
    }
}

@Composable
private fun ToggleIcon(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Box(contentAlignment = Alignment.Center) {
        PressButton(onClick = onClick) {
            Icon(icon, label, tint = if (active) Color.White else Color.White.copy(alpha = 0.55f), modifier = Modifier.size(24.dp))
        }
        if (active) Box(
            Modifier.align(Alignment.BottomCenter).offset(y = (-2).dp).size(4.dp).clip(CircleShape).background(Color.White),
        )
    }
}
