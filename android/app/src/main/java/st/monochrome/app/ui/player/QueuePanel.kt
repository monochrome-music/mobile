package st.monochrome.app.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.res.Resources
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import st.monochrome.app.R
import st.monochrome.app.data.Track
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.cover
import st.monochrome.app.playback.QueueEntry
import st.monochrome.app.playback.QueueSource
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.ExplicitBadge
import st.monochrome.app.ui.components.monoSwitchColors

private sealed interface QueueItem {
    val key: String

    data class Header(override val key: String, val title: String, val source: QueueSource) : QueueItem
    data class Song(val entry: QueueEntry) : QueueItem {
        override val key get() = entry.uid
    }
    data class Hint(override val key: String, val text: String) : QueueItem
}

private fun buildItems(res: Resources, upcoming: List<QueueEntry>, autoplay: Boolean, shuffle: Boolean, radio: String? = null, loading: Boolean = false): List<QueueItem> {
    val out = ArrayList<QueueItem>()
    var last: Pair<QueueSource, String?>? = null
    upcoming.forEach { e ->
        val group = e.source to (if (e.source == QueueSource.Context) e.from else null)
        if (group != last) {
            val title = when (e.source) {
                QueueSource.Queue -> res.getString(R.string.queue_next_in_queue)
                QueueSource.Context -> e.from?.let { res.getString(R.string.queue_next_from, it) }
                    ?: res.getString(if (shuffle) R.string.queue_up_next_shuffling else R.string.queue_up_next)
                QueueSource.Auto -> radio ?: res.getString(R.string.queue_autoplay)
            }
            out.add(QueueItem.Header("h-${out.size}-${e.source}", title, e.source))
            last = group
        }
        out.add(QueueItem.Song(e))
    }
    if (loading) out.add(QueueItem.Hint("radio-loading", res.getString(R.string.queue_finding_more)))
    if (radio == null && upcoming.none { it.source == QueueSource.Auto }) {
        out.add(QueueItem.Header("h-auto", res.getString(R.string.queue_autoplay), QueueSource.Auto))
        if (!autoplay) out.add(QueueItem.Hint("hint-auto", res.getString(R.string.queue_autoplay_hint)))
    }
    return out
}

@Composable
fun QueuePanel(modifier: Modifier = Modifier) {
    val mono = LocalMono.current
    val state by mono.player.state.collectAsStateWithLifecycle()
    val lib by mono.library.state.collectAsStateWithLifecycle()
    val radio by mono.container.radio.state.collectAsStateWithLifecycle()
    val radioLoading by mono.container.radio.loading.collectAsStateWithLifecycle()
    val res = LocalResources.current
    val items = remember(res, state.upcoming, lib.autoplay, state.shuffle, radio, radioLoading) { buildItems(res, state.upcoming, lib.autoplay, state.shuffle, radio?.name, radioLoading) }

    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var rowHeight by remember { mutableFloatStateOf(1f) }
    var pending by remember { mutableStateOf(false) }
    LaunchedEffect(state.upcoming) { pending = false }
    val latest by rememberUpdatedState(state.upcoming)

    fun step(key: String, dir: Int) {
        if (pending) return
        val list = latest
        val i = list.indexOfFirst { it.uid == key }
        val j = i + dir
        if (i < 0 || j !in list.indices) return
        val a = list[i]
        val b = list[j]
        if (b.source == QueueSource.Auto && a.source != QueueSource.Auto) return
        pending = true
        dragOffset -= dir * rowHeight
        mono.player.move(a.index, b.index)
    }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = "queue-actions") { QueueActions() }
        items(items, key = { it.key }) { item ->
            when (item) {
                is QueueItem.Header -> SectionHeader(
                    item,
                    autoplay = lib.autoplay,
                    radio = radio != null,
                    onAutoplay = mono.player::setAutoplay,
                    onClear = mono.player::clearQueue,
                    modifier = Modifier.animateItem(),
                )
                is QueueItem.Hint -> Text(
                    item.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.5f),
                    modifier = Modifier.animateItem().padding(horizontal = 24.dp, vertical = 4.dp),
                )
                is QueueItem.Song -> {
                    val e = item.entry
                    val dragging = draggingKey == e.uid
                    val lift by animateFloatAsState(if (dragging) 1f else 0f, label = "lift")
                    Box(
                        Modifier
                            .then(if (dragging) Modifier else Modifier.animateItem())
                            .zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer {
                                translationY = if (dragging) dragOffset else 0f
                                scaleX = 1f + 0.03f * lift
                                scaleY = scaleX
                                shadowElevation = 16f * lift
                                shape = RoundedCornerShape(10.dp)
                                clip = lift > 0f
                            }
                            .onSizeChanged { rowHeight = it.height.toFloat() },
                    ) {
                        SwipeRow(
                            e.track,
                            lifted = lift,
                            canDrag = !state.shuffle,
                            onClick = { mono.player.skipTo(e.index) },
                            onRemove = { mono.player.remove(e.index) },
                            dragModifier = Modifier.pointerInput(e.uid) {
                                detectVerticalDragGestures(
                                    onDragStart = { draggingKey = e.uid; dragOffset = 0f },
                                    onDragEnd = { draggingKey = null; dragOffset = 0f },
                                    onDragCancel = { draggingKey = null; dragOffset = 0f },
                                ) { change, dy ->
                                    change.consume()
                                    dragOffset += dy
                                    if (dragOffset > rowHeight * 0.55f) step(e.uid, 1)
                                    else if (dragOffset < -rowHeight * 0.55f) step(e.uid, -1)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(
    header: QueueItem.Header,
    autoplay: Boolean,
    radio: Boolean,
    onAutoplay: (Boolean) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 18.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (header.source == QueueSource.Auto) {
            Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(header.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (header.source == QueueSource.Auto) Text(
                stringResource(if (radio) R.string.queue_infinite_radio else R.string.queue_similar),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.55f),
            )
        }
        when (header.source) {
            QueueSource.Queue -> TextButton(onClick = onClear) { Text(stringResource(R.string.action_clear), color = Color.White.copy(alpha = 0.8f)) }
            QueueSource.Auto -> if (!radio) Switch(
                checked = autoplay,
                onCheckedChange = onAutoplay,
                colors = monoSwitchColors(),
            )
            QueueSource.Context -> {}
        }
    }
}

@Composable
private fun SwipeRow(
    track: Track,
    lifted: Float,
    canDrag: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    dragModifier: Modifier,
) {
    val dismiss = rememberSwipeToDismissBoxState()
    LaunchedEffect(dismiss.currentValue) {
        if (dismiss.currentValue != SwipeToDismissBoxValue.Settled) onRemove()
    }
    SwipeToDismissBox(
        state = dismiss,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            if (dismiss.dismissDirection == SwipeToDismissBoxValue.EndToStart) Box(
                Modifier.fillMaxSize().background(Color(0xFF8E2A2A)).padding(horizontal = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) { Icon(Icons.Rounded.Delete, stringResource(R.string.action_remove), tint = Color.White) }
        },
    ) {
        Row(
            Modifier.fillMaxWidth()
                .background(Color(0xFF121212).copy(alpha = 0.0f + 0.95f * lifted))
                .clickable(onClick = onClick)
                .padding(start = 24.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                .alpha(if (LocalMono.current.container.menu.blocked.collectAsStateWithLifecycle().value.hides(track)) 0.4f else 1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(track.cover, Modifier.size(46.dp), radius = 4.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (track.explicit) ExplicitBadge()
                    Text(track.artistLine, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (canDrag) Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).then(dragModifier),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.DragHandle, stringResource(R.string.queue_reorder), tint = Color.White.copy(alpha = 0.5f)) }
        }
    }
}
