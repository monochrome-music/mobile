package st.monochrome.app.ui.player

import st.monochrome.app.ui.components.GlassMenu
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.data.LyricLine
import st.monochrome.app.data.LyricWord
import st.monochrome.app.data.Lyrics
import st.monochrome.app.data.Track
import st.monochrome.app.data.artistLine
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.LoadingState
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.glass
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.LyricsExport
import st.monochrome.core.LyricsFormat
import st.monochrome.app.R
import kotlin.math.abs
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

private val Dim = Color.White.copy(alpha = 0.34f)
private const val GAP_MS = 5500L

private sealed interface Entry {
    val start: Long
    val end: Long

    data class Line(val index: Int, val line: LyricLine, override val start: Long, override val end: Long) : Entry
    data class Gap(override val start: Long, override val end: Long) : Entry
}

private data class Live(val active: Int = -1, val focus: Int = -1, val lines: Set<Int> = emptySet(), val background: Set<Int> = emptySet()) {
    fun distance(i: Int): Int = if (active < 0) i + 1 else lines.fold(abs(i - active)) { d, l -> minOf(d, abs(i - l)) }
}

private fun liveAt(entries: List<Entry>, pos: Long): Live {
    val p = pos + 120
    var active = -1
    for (i in entries.indices) {
        val e = entries[i]
        if (e.start > p) break
        if (e is Entry.Gap && p >= e.end) continue
        active = i
    }
    if (active < 0) return Live()
    val lines = HashSet<Int>()
    val background = HashSet<Int>()
    var focus = active
    if (entries[active] is Entry.Line) lines.add(active)
    for (i in maxOf(0, active - 12) until active) {
        val e = entries[i] as? Entry.Line ?: continue
        val sung = e.line.words.maxOfOrNull { it.endMs }
        if (if (sung != null) sung > pos else e.end > p) {
            lines.add(i)
            if (i >= active - 3) focus = minOf(focus, i)
        } else if ((e.line.background.maxOfOrNull { it.endMs } ?: 0L) > pos) {
            background.add(i)
        }
    }
    return Live(active, focus, lines, background)
}

@Composable
fun LyricsPanel(track: Track, modifier: Modifier = Modifier) {
    val mono = LocalMono.current
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("lyrics", Context.MODE_PRIVATE) }
    var romanize by remember { mutableStateOf(prefs.getBoolean("lyrics-romanize", false)) }
    var translate by remember { mutableStateOf(prefs.getBoolean("lyrics-translate", false)) }
    var romaji by remember { mutableStateOf(prefs.getBoolean("lyricsRomajiMode", false)) }
    var offset by remember(track.id) { mutableLongStateOf(mono.container.lyrics.offset(track.id)) }
    var lyrics by remember(track.id) { mutableStateOf(mono.container.lyrics.peek(track)) }
    var pending by remember { mutableStateOf<LyricsExport?>(null) }
    var switched by remember(track.id) { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = pending
        pending = null
        if (uri != null && file != null) runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(file.content.toByteArray()) } }
    }
    LaunchedEffect(track.id) { if (lyrics == null) lyrics = mono.container.lyrics.get(track) }
    val loaded = lyrics != null
    LaunchedEffect(track.id, loaded, romanize, switched) {
        val l = lyrics ?: return@LaunchedEffect
        if (romanize && l.allLines().any { it.romanized == null && !isLatin(it.text) }) lyrics = mono.container.lyrics.romanize(track)
    }
    LaunchedEffect(track.id, loaded, translate, switched) {
        val l = lyrics ?: return@LaunchedEffect
        if (translate && l.allLines().any { it.translation == null }) lyrics = mono.container.lyrics.translate(track)
    }
    fun setPref(key: String, on: Boolean) = prefs.edit().putBoolean(key, on).apply()
    fun setOffset(ms: Long) {
        offset = ms
        mono.container.lyrics.setOffset(track.id, ms)
    }
    fun export(format: LyricsFormat, file: Boolean) {
        val e = mono.container.lyrics.export(track, format) ?: return
        if (file) {
            pending = e
            save.launch(e.filename)
        } else {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, e.filename)
                putExtra(Intent.EXTRA_TITLE, e.filename)
                putExtra(Intent.EXTRA_TEXT, e.content)
            }
            context.startActivity(Intent.createChooser(send, null))
        }
    }
    Box(modifier.fillMaxSize()) {
        when (val v = lyrics) {
            null -> LoadingState()
            else -> {
                val synced = v.synced
                val plainLines = remember(v.plainLines, romaji) { display(v.plainLines, romaji) }
                when {
                    synced != null -> {
                        val lines = remember(synced, romaji) { display(synced, romaji) }
                        SyncedLyrics(track.id, lines, v.source ?: "lrc.red", offset, romanize, translate)
                    }
                    v.plain != null -> Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 28.dp, end = 28.dp, top = 64.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (plainLines.isEmpty()) {
                            Text(v.plain, style = PlainStyle, color = Color.White.copy(alpha = 0.85f))
                        } else {
                            plainLines.forEach { line ->
                                Column {
                                    Text(line.text, style = PlainStyle, color = Color.White.copy(alpha = 0.85f))
                                    Sublines(line, romanize, translate)
                                }
                            }
                        }
                        v.source?.let {
                            Text(stringResource(R.string.lyrics_source, it), style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.4f), modifier = Modifier.padding(top = 14.dp))
                        }
                    }
                    v.instrumental -> MessageState(stringResource(R.string.lyrics_instrumental_title), stringResource(R.string.lyrics_instrumental_body), icon = Icons.Rounded.Lyrics)
                    else -> MessageState(stringResource(R.string.lyrics_empty_title), stringResource(R.string.lyrics_empty_body), icon = Icons.Rounded.Lyrics)
                }
                if (synced != null || v.plain != null) {
                    val japanese = remember(v, track.id) { Romaji.available && (Romaji.hasJapanese(track.title) || Romaji.hasJapanese(track.artistLine) || v.allLines().any { Romaji.hasJapanese(it.text) }) }
                    Row(
                        Modifier.align(Alignment.TopEnd).padding(horizontal = 20.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Chip(stringResource(R.string.lyrics_romanization), romanize) { romanize = !romanize; setPref("lyrics-romanize", romanize) }
                        Chip(stringResource(R.string.lyrics_translate_english), translate) { translate = !translate; setPref("lyrics-translate", translate) }
                        Box {
                            var menu by remember { mutableStateOf(false) }
                            var providersOpen by remember { mutableStateOf(false) }
                            var sourcesOpen by remember { mutableStateOf(false) }
                            if (sourcesOpen) LyricsSourcesSheet(track, onPick = { lyrics = it; switched++ }, onDismiss = { sourcesOpen = false })
                            if (providersOpen) LyricsProvidersSheet {
                                providersOpen = false
                                scope.launch { lyrics = mono.container.lyrics.get(track) }
                            }
                            Box(
                                Modifier.size(34.dp).glass(CircleShape, clear = true).clickable { menu = true },
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Rounded.MoreHoriz, stringResource(R.string.lyrics_options), tint = Color.White.copy(alpha = 0.85f)) }
                            GlassMenu(menu, onDismissRequest = { menu = false }) {
                                if (synced != null) {
                                    Text(
                                        stringResource(R.string.lyrics_sync_offset, String.format(LocalConfiguration.current.locales[0], "%+.1f", offset / 1000.0)),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Mono.Muted,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    )
                                    MenuRow(Icons.Rounded.Remove, stringResource(R.string.lyrics_earlier)) { setOffset(offset - 500) }
                                    MenuRow(Icons.Rounded.Add, stringResource(R.string.lyrics_later)) { setOffset(offset + 500) }
                                    MenuRow(Icons.Rounded.Refresh, stringResource(R.string.lyrics_reset_offset), enabled = offset != 0L) { setOffset(0) }
                                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                                }
                                if (japanese) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.lyrics_romaji)) },
                                        leadingIcon = { Icon(Icons.Rounded.Translate, null, tint = Mono.Muted) },
                                        trailingIcon = { Checkbox(romaji, onCheckedChange = null) },
                                        onClick = { romaji = !romaji; setPref("lyricsRomajiMode", romaji) },
                                    )
                                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                                }
                                if (synced != null) {
                                    MenuRow(Icons.Rounded.Share, stringResource(R.string.lyrics_share_ttml)) { menu = false; export(LyricsFormat.TTML, file = false) }
                                    MenuRow(Icons.Rounded.Download, stringResource(R.string.lyrics_save_ttml)) { menu = false; export(LyricsFormat.TTML, file = true) }
                                    MenuRow(Icons.Rounded.Share, stringResource(R.string.lyrics_share_lrc)) { menu = false; export(LyricsFormat.LRC, file = false) }
                                    MenuRow(Icons.Rounded.Download, stringResource(R.string.lyrics_save_lrc)) { menu = false; export(LyricsFormat.LRC, file = true) }
                                }
                                MenuRow(Icons.Rounded.Share, stringResource(R.string.lyrics_share_text)) { menu = false; export(LyricsFormat.PLAIN, file = false) }
                                MenuRow(Icons.Rounded.Download, stringResource(R.string.lyrics_save_text)) { menu = false; export(LyricsFormat.PLAIN, file = true) }
                                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                                MenuRow(Icons.Rounded.SwapHoriz, stringResource(R.string.lyrics_switch)) { menu = false; sourcesOpen = true }
                                MenuRow(Icons.Rounded.Tune, stringResource(R.string.lyrics_providers)) { menu = false; providersOpen = true }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val PlainStyle = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
private val SubStyle = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)

private fun Lyrics.allLines(): List<LyricLine> = synced.orEmpty() + plainLines

private fun isLatin(s: String) = s.all { it.code <= 0x024F }

private fun display(lines: List<LyricLine>, romaji: Boolean): List<LyricLine> {
    if (!romaji || !Romaji.available) return lines
    return lines.map { line ->
        if (!Romaji.hasJapanese(line.text) && line.background.none { Romaji.hasJapanese(it.text) }) return@map line
        val text = Romaji.convert(line.text)
        val words = if (line.words.isNotEmpty() && text != line.text) listOf(LyricWord(line.words.first().startMs, line.words.last().endMs, text)) else line.words
        val bg = line.background.map { w -> w.copy(text = Romaji.convert(w.text) + if (w.text.endsWith(" ")) " " else "") }
        line.copy(text = text, words = words, background = bg)
    }
}

@Composable
private fun Chip(title: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(34.dp).then(if (on) Modifier.clip(CircleShape).background(Color.White) else Modifier.glass(CircleShape, clear = true)).clickable(onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = if (on) Color.Black else Color.White.copy(alpha = 0.85f))
    }
}

@Composable
private fun MenuRow(icon: ImageVector, title: String, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(title) },
        leadingIcon = { Icon(icon, null, tint = Mono.Muted) },
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun Sublines(line: LyricLine, romanize: Boolean, translate: Boolean, end: Boolean = false) {
    val align = if (end) TextAlign.End else TextAlign.Start
    val r = line.romanized
    if (romanize && r != null && r != line.text) Text(r, style = SubStyle, color = Color.White.copy(alpha = 0.6f), textAlign = align, modifier = Modifier.padding(top = 4.dp))
    val t = line.translation
    if (translate && t != null && t != line.text) Text(t, style = SubStyle.copy(fontStyle = FontStyle.Italic), color = Color.White.copy(alpha = 0.5f), textAlign = align, modifier = Modifier.padding(top = 4.dp))
}

private fun buildEntries(lines: List<LyricLine>): List<Entry> {
    val out = ArrayList<Entry>()
    lines.firstOrNull()?.let { if (it.timeMs >= GAP_MS) out.add(Entry.Gap(0, it.timeMs)) }
    var sung = 0L
    lines.forEachIndexed { i, line ->
        val next = lines.getOrNull(i + 1)?.timeMs ?: Long.MAX_VALUE
        val end = if (line.endMs > line.timeMs) line.endMs else next
        out.add(Entry.Line(i, line, line.timeMs, end))
        sung = maxOf(sung, line.endMs)
        if (line.endMs > 0 && next != Long.MAX_VALUE && next - sung >= GAP_MS) out.add(Entry.Gap(sung, next))
    }
    return out
}

@Composable
private fun rememberSmoothPosition(offset: Long): MutableLongState {
    val mono = LocalMono.current
    val state by mono.player.state.collectAsStateWithLifecycle()
    val pos = remember { mutableLongStateOf(mono.player.positionNow() - offset) }
    LaunchedEffect(state.isPlaying, offset) {
        pos.longValue = mono.player.positionNow() - offset
        if (!state.isPlaying) return@LaunchedEffect
        while (true) withFrameMillis { pos.longValue = mono.player.positionNow() - offset }
    }
    val coarse by mono.player.position.collectAsStateWithLifecycle(pos.longValue)
    LaunchedEffect(coarse, offset) { if (!state.isPlaying) pos.longValue = coarse - offset }
    return pos
}

@Composable
private fun SyncedLyrics(key: String, lines: List<LyricLine>, source: String, offset: Long, romanize: Boolean, translate: Boolean) {
    val mono = LocalMono.current
    val entries = remember(lines) { buildEntries(lines) }
    val smooth = rememberSmoothPosition(offset)
    val live by remember(entries) { derivedStateOf { liveAt(entries, smooth.longValue) } }
    val focus = live.focus
    val listState = rememberLazyListState()
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    var lastDrag by remember { mutableLongStateOf(0L) }
    var settled by remember(key) { mutableStateOf(false) }
    val density = LocalDensity.current
    val wordSynced = remember(lines) { lines.any { it.words.isNotEmpty() } }

    LaunchedEffect(dragged) { if (dragged) lastDrag = System.currentTimeMillis() }
    LaunchedEffect(focus, dragged) {
        if (focus < 0 || dragged || System.currentTimeMillis() - lastDrag < 3000) return@LaunchedEffect
        val anchor = (listState.layoutInfo.viewportSize.height * 0.24f).toInt()
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focus }
        when {
            !settled -> {
                listState.scrollToItem(focus, -anchor)
                settled = true
            }
            item != null -> listState.animateScrollBy(
                (item.offset - anchor).toFloat(),
                spring(dampingRatio = 1f, stiffness = 90f),
            )
            else -> listState.animateScrollToItem(focus, -anchor)
        }
    }

    val userScrolling = dragged || System.currentTimeMillis() - lastDrag < 3000
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 56.dp, bottom = with(density) { 360.dp }),
    ) {
        itemsIndexed(entries, key = { i, e -> "$i-${e.start}" }) { i, entry ->
            when (entry) {
                is Entry.Gap -> GapDots(entry, i == live.active, smooth)
                is Entry.Line -> LineItem(
                    entry,
                    isActive = i in live.lines,
                    bgLive = i in live.background,
                    distance = if (userScrolling) 0 else live.distance(i),
                    wordSynced = wordSynced,
                    smooth = smooth,
                    romanize = romanize,
                    translate = translate,
                    onClick = { mono.player.seekTo((entry.start + offset).coerceAtLeast(0)) },
                )
            }
        }
        item {
            Text(
                stringResource(R.string.lyrics_source, source),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.4f),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 28.dp),
            )
        }
    }
}

private val LineStyle = TextStyle(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp)
private val BgStyle = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)

@Composable
private fun LineItem(
    entry: Entry.Line,
    isActive: Boolean,
    bgLive: Boolean,
    distance: Int,
    wordSynced: Boolean,
    smooth: MutableLongState,
    romanize: Boolean,
    translate: Boolean,
    onClick: () -> Unit,
) {
    val line = entry.line
    val scale = animateFloatAsState(if (isActive) 1f else 0.95f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessLow), label = "s")
    val fade = animateFloatAsState(if (isActive || distance == 0) 1f else (0.75f - distance.coerceAtMost(4) * 0.1f), tween(450), label = "f")
    val lit = animateFloatAsState(if (isActive) 1f else 0f, tween(if (isActive) 120 else 600), label = "l")
    val bgLit = animateFloatAsState(if (isActive || bgLive) 1f else 0f, tween(if (isActive || bgLive) 120 else 600), label = "b")
    val showBg = isActive || bgLive || bgLit.value > 0f
    val align = if (line.alignEnd) Alignment.End else Alignment.Start
    val showLit = isActive || lit.value > 0f
    val flipped = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(
        Modifier.fillMaxWidth()
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                alpha = fade.value
                compositingStrategy = CompositingStrategy.ModulateAlpha
                transformOrigin = TransformOrigin(if (line.alignEnd != flipped) 1f else 0f, 0.5f)
            }
            .clip(RoundedCornerShape(14.dp))
            .clickable(remember { MutableInteractionSource() }, null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalAlignment = align,
    ) {
        if (line.words.isNotEmpty()) {
            Words(line.words, LineStyle, line.alignEnd, showLit, { lit.value }, smooth)
        } else if (line.text.isNotBlank()) {
            val color by animateColorAsState(if (isActive) Color.White else if (wordSynced) Dim else Color.White.copy(alpha = 0.4f), tween(400), label = "c")
            Text(line.text, style = LineStyle, color = color)
        }
        if (line.background.isNotEmpty()) {
            Box(Modifier.padding(top = 6.dp)) { Words(line.background, BgStyle, line.alignEnd, showBg, { bgLit.value * 0.85f }, smooth) }
        }
        Sublines(line, romanize, translate, line.alignEnd)
    }
}

private fun groups(words: List<LyricWord>): List<List<LyricWord>> {
    val out = ArrayList<MutableList<LyricWord>>()
    var cur = ArrayList<LyricWord>()
    for (w in words) {
        cur.add(w)
        if (w.text.endsWith(" ")) {
            out.add(cur)
            cur = ArrayList()
        }
    }
    if (cur.isNotEmpty()) out.add(cur)
    return out
}

private fun reading(words: List<LyricWord>, screen: LayoutDirection): LayoutDirection {
    for (w in words) for (c in w.text) when (Character.getDirectionality(c)) {
        Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return LayoutDirection.Ltr
        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return LayoutDirection.Rtl
    }
    return screen
}

@Composable
private fun Words(words: List<LyricWord>, style: TextStyle, end: Boolean, showLit: Boolean, lit: () -> Float, smooth: MutableLongState) {
    val grouped = remember(words) { groups(words) }
    val screen = LocalLayoutDirection.current
    val reading = remember(words, screen) { reading(words, screen) }
    CompositionLocalProvider(LocalLayoutDirection provides reading) {
        FlowRow(horizontalArrangement = if (end == (reading == screen)) Arrangement.End else Arrangement.Start) {
            grouped.forEach { group ->
                Row {
                    group.forEach { w -> if (showLit) LitWord(w, style, lit, smooth) else Text(w.text, style = style, color = Dim) }
                }
            }
        }
    }
}

@Composable
private fun LitWord(word: LyricWord, style: TextStyle, lit: () -> Float, smooth: MutableLongState) {
    val edge = with(LocalDensity.current) { 22.dp.toPx() }
    val lift = with(LocalDensity.current) { 2.5.dp.toPx() }
    val span = (word.endMs - word.startMs).coerceAtLeast(1)
    fun progress(): Float = ((smooth.longValue - word.startMs).toFloat() / span).coerceIn(0f, 1f)
    Box(Modifier.graphicsLayer { translationY = -lift * progress() * lit() }) {
        Text(word.text, style = style, color = Dim)
        Text(
            word.text,
            style = style,
            color = Color.White,
            modifier = Modifier
                .graphicsLayer {
                    alpha = lit()
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithContent {
                    val p = progress()
                    if (p <= 0f) return@drawWithContent
                    if (p >= 1f) {
                        drawContent()
                        return@drawWithContent
                    }
                    drawContent()
                    val x = (size.width + edge) * p
                    drawRect(
                        if (layoutDirection == LayoutDirection.Rtl) Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = size.width - x, endX = size.width - x + edge)
                        else Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = x - edge, endX = x),
                        blendMode = BlendMode.DstIn,
                    )
                },
        )
    }
}

@Composable
private fun GapDots(gap: Entry.Gap, active: Boolean, smooth: MutableLongState) {
    AnimatedVisibility(
        active,
        enter = fadeIn(tween(300)) + expandVertically(tween(350)),
        exit = fadeOut(tween(250)) + shrinkVertically(tween(350)),
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val span = (gap.end - gap.start).coerceAtLeast(1).toFloat()
            repeat(3) { i ->
                Box(
                    Modifier.size(14.dp)
                        .graphicsLayer {
                            val p = ((smooth.longValue - gap.start) / span).coerceIn(0f, 1f)
                            val local = ((p * 3f) - i).coerceIn(0f, 1f)
                            val breathe = 1f + 0.12f * kotlin.math.sin(smooth.longValue / 260.0).toFloat()
                            alpha = 0.3f + 0.7f * local
                            scaleX = breathe * (0.85f + 0.15f * local)
                            scaleY = scaleX
                        }
                        .clip(CircleShape)
                        .background(Color.White),
                )
            }
        }
    }
}
