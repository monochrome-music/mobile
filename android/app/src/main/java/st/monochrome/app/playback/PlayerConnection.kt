package st.monochrome.app.playback

import android.content.ComponentName
import android.content.Context
import androidx.annotation.StringRes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.stateIn
import st.monochrome.app.MonoApp
import st.monochrome.app.R
import st.monochrome.app.data.Library
import st.monochrome.app.data.RadioSession
import st.monochrome.app.data.StreamQuality
import st.monochrome.app.data.Track
import st.monochrome.core.CastDevice
import st.monochrome.core.ConnectPlayback
import st.monochrome.core.SourceChoice

data class QueueEntry(val index: Int, val uid: String, val track: Track, val source: QueueSource, val from: String?)

data class PlayerState(
    val current: Track? = null,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val buffering: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val queue: List<Track> = emptyList(),
    val index: Int = 0,
    val durationMs: Long = 0,
    val hasNext: Boolean = false,
    val upcoming: List<QueueEntry> = emptyList(),
    @StringRes val error: Int? = null,
    val currentFrom: String? = null,
    val currentSource: QueueSource = QueueSource.Context,
    val previous: Track? = null,
    val next: Track? = null,
    val quality: String? = null,
) {
    val active: Boolean get() = current != null
}

class PlayerConnection(context: Context, private val library: Library) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controller: MediaController? = null
    private val pending = ArrayList<(MediaController) -> Unit>()
    private val radio = (context.applicationContext as MonoApp).container.radio
    private val streaming = (context.applicationContext as MonoApp).container.streaming
    private val offline by lazy { (context.applicationContext as MonoApp).container.offline }
    private val resolver = (context.applicationContext as MonoApp).container.resolver
    private val downloads = (context.applicationContext as MonoApp).container.downloads
    val connect = (context.applicationContext as MonoApp).container.connect
    val party = (context.applicationContext as MonoApp).container.party

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = combine(_state, connect.status, connect.casting, party.following) { local, s, c, following ->
        s.remote?.takeIf { it.track != null && !following }?.let(::remoteState)?.copy(buffering = c != null && (c.connecting || c.buffering)) ?: local
    }.stateIn(scope, SharingStarted.Eagerly, PlayerState())

    val remote: Boolean get() = connect.status.value.remote?.track != null && !party.following.value

    init {
        val app = context.applicationContext
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        scope.launch {
            val c = MediaController.Builder(context, token).buildAsync().await()
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = sync()
            })
            sync()
            pending.forEach { it(c) }
            pending.clear()
            restore(app, c)
        }
    }

    private suspend fun restore(context: Context, c: MediaController) {
        if (c.mediaItemCount > 0) return
        val saved = withContext(Dispatchers.IO) { ResumeQueue.load(context) } ?: return
        if (c.mediaItemCount > 0 || !c.isConnected) return
        val q = streaming.now
        c.shuffleModeEnabled = saved.shuffle
        c.repeatMode = saved.repeat
        c.setMediaItems(saved.items.map { it.track.toMediaItem(q, it.source, it.from) }, saved.index, saved.positionMs)
    }

    private fun remoteState(p: ConnectPlayback): PlayerState {
        val index = p.index.toInt().coerceIn(0, (p.queue.size - 1).coerceAtLeast(0))
        val queue = p.queue.ifEmpty { listOfNotNull(p.track) }
        return PlayerState(
            current = p.track,
            isPlaying = p.playing,
            playWhenReady = p.playing,
            shuffle = p.shuffle,
            repeat = when (p.repeat) {
                1 -> Player.REPEAT_MODE_ALL
                2 -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            },
            queue = queue,
            index = index,
            durationMs = (p.duration * 1000).toLong().takeIf { it > 0 } ?: p.track?.durationMs ?: 0,
            hasNext = index < queue.size - 1,
            upcoming = queue.drop(index + 1).mapIndexed { i, t -> QueueEntry(index + 1 + i, "remote_${index + 1 + i}", t, QueueSource.Context, null) },
            previous = queue.getOrNull(index - 1),
            next = queue.getOrNull(index + 1),
        )
    }

    private fun routed(action: String, value: Double? = null): Boolean {
        if (!remote) return false
        connect.command(action, value)
        return true
    }

    fun playHere() = connect.transfer(connect.deviceId)

    fun transferTo(id: String) {
        if (party.blocked()) return
        connect.transfer(id)
    }

    fun castTo(device: CastDevice) {
        if (party.blocked()) return
        connect.castTo(device)
    }

    private val casting: Boolean get() = connect.casting.value != null

    private fun withController(block: (MediaController) -> Unit) {
        controller?.let(block) ?: pending.add(block)
    }

    private fun sync() {
        val c = controller ?: return
        val queue = (0 until c.mediaItemCount).mapNotNull { c.getMediaItemAt(it).track }
        val dur = c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: c.currentMediaItem?.track?.durationMs ?: 0
        _state.value = PlayerState(
            current = c.currentMediaItem?.track,
            isPlaying = c.isPlaying,
            playWhenReady = c.playWhenReady,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            shuffle = c.shuffleModeEnabled,
            repeat = c.repeatMode,
            queue = queue,
            index = c.currentMediaItemIndex,
            durationMs = dur,
            hasNext = c.hasNextMediaItem(),
            upcoming = upcoming(c),
            error = c.playerError?.let { friendlyError(it.errorCodeName) },
            currentFrom = c.currentMediaItem?.from,
            currentSource = c.currentMediaItem?.source ?: QueueSource.Context,
            previous = c.previousMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { c.getMediaItemAt(it).track },
            next = c.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { c.getMediaItemAt(it).track },
            quality = c.currentMediaItem?.quality,
        )
    }

    @StringRes
    private fun friendlyError(code: String): Int = when {
        "NETWORK" in code -> R.string.playback_error_connection
        "BAD_HTTP_STATUS" in code -> R.string.playback_error_stream_unavailable
        "IO_UNSPECIFIED" in code -> R.string.playback_error_load_track
        else -> R.string.playback_error_generic
    }

    val position = flow {
        while (true) {
            emit(positionNow())
            delay(if (state.value.isPlaying) 200 else 600)
        }
    }.distinctUntilChanged()

    fun positionNow(): Long {
        val s = connect.status.value
        val r = s.remote?.takeIf { it.track != null } ?: return controller?.currentPosition ?: 0
        val waiting = connect.casting.value?.let { it.connecting || it.buffering } == true
        val elapsed = if (r.playing && !waiting) (System.currentTimeMillis() - s.remoteAtMs).coerceAtLeast(0) else 0
        val ms = (r.position * 1000).toLong() + elapsed
        val dur = (r.duration * 1000).toLong()
        return if (dur > 0) ms.coerceAtMost(dur) else ms
    }

    fun bufferedNow(): Long = if (remote) 0 else controller?.bufferedPosition ?: 0

    fun setQuality(q: StreamQuality) {
        requeue(streaming.setDefault(q))
        connect.reloadCast()
    }

    fun setMobileQuality(q: StreamQuality?) = requeue(streaming.setMobile(q))

    private fun requeue(q: StreamQuality) {
        withController { c ->
            val cur = c.currentMediaItemIndex
            for (i in 0 until c.mediaItemCount) {
                if (i == cur) continue
                val item = c.getMediaItemAt(i)
                val updated = item.withQuality(q)
                if (updated !== item) c.replaceMediaItem(i, updated)
            }
            if (cur in 0 until c.mediaItemCount) {
                val item = c.getMediaItemAt(cur)
                val updated = item.withQuality(q)
                if (updated !== item) {
                    val pos = c.currentPosition
                    c.replaceMediaItem(cur, updated)
                    c.seekTo(cur, pos)
                }
            }
        }
    }

    fun setSource(track: Track, choice: SourceChoice) {
        resolver.choose(track, choice)
        if (downloads.localPath(track.id) != null) return
        withController { c ->
            for (i in 0 until c.mediaItemCount) {
                val item = c.getMediaItemAt(i)
                if (item.mediaId != track.id) continue
                val pos = c.currentPosition
                c.replaceMediaItem(i, item.reopened())
                if (i == c.currentMediaItemIndex) {
                    c.seekTo(i, pos)
                    if (c.playerError != null) c.prepare()
                }
            }
        }
    }

    private fun items(tracks: List<Track>, source: QueueSource = QueueSource.Context, from: String? = null): List<MediaItem> {
        val q = streaming.now
        return tracks.filter { offline.canPlay(it) }.map { it.toMediaItem(q, source, from) }
    }

    fun play(tracks: List<Track>, start: Int = 0, shuffle: Boolean = false, from: String? = null, session: RadioSession? = null) {
        if (party.blocked()) return
        withController { c ->
            radio.set(session)
            val playable = tracks.filter { offline.canPlay(it) }
            if (playable.isEmpty()) return@withController
            val startTrack = tracks.getOrNull(start)
            val startIndex = if (shuffle) (playable.indices).random() else playable.indexOfFirst { it.id == startTrack?.id }.coerceAtLeast(0)
            val queued = (c.currentMediaItemIndex + 1 until c.mediaItemCount)
                .map { c.getMediaItemAt(it) }
                .filter { it.source == QueueSource.Queue }
            c.shuffleModeEnabled = shuffle
            c.setMediaItems(items(playable, QueueSource.Context, from), startIndex, 0)
            if (queued.isNotEmpty()) c.addMediaItems(startIndex + 1, queued)
            c.prepare()
            c.play()
        }
    }

    fun startRadio(seeds: List<Track>, name: String) {
        if (party.blocked()) return
        val playable = seeds.filter { it.playable }
        if (playable.isEmpty()) return
        val session = RadioSession(name, playable)
        withController { c ->
            val cur = c.currentMediaItemIndex
            if (casting || c.currentMediaItem?.mediaId != playable.first().id || c.playerError != null || c.playbackState == Player.STATE_ENDED) {
                return@withController play(playable.take(5), from = name, session = session)
            }
            radio.set(session)
            c.shuffleModeEnabled = false
            for (i in c.mediaItemCount - 1 downTo cur + 1) {
                if (c.getMediaItemAt(i).source != QueueSource.Queue) c.removeMediaItem(i)
            }
            if (cur > 0) c.removeMediaItems(0, cur)
            val rest = items(playable.take(5).drop(1), QueueSource.Context, name)
            if (rest.isNotEmpty()) c.addMediaItems(rest)
            c.play()
        }
    }

    fun playNext(track: Track) {
        if (party.blocked()) return
        if (casting) connect.enqueue(listOf(track), true) else withController { c ->
            if (c.mediaItemCount == 0) return@withController play(listOf(track))
            c.addMediaItems(c.currentMediaItemIndex + 1, items(listOf(track), QueueSource.Queue))
        }
    }

    fun addToQueue(track: Track) = addToQueue(listOf(track))

    fun addToQueue(tracks: List<Track>) {
        if (tracks.isEmpty() || party.blocked()) return
        if (casting) connect.enqueue(tracks, false) else withController { c ->
            if (c.mediaItemCount == 0) return@withController play(tracks)
            var at = c.currentMediaItemIndex + 1
            while (at < c.mediaItemCount && c.getMediaItemAt(at).source == QueueSource.Queue) at++
            c.addMediaItems(at, items(tracks, QueueSource.Queue))
        }
    }

    fun clearQueue() {
        if (party.blocked()) return
        withController { c ->
            for (i in c.mediaItemCount - 1 downTo c.currentMediaItemIndex + 1) {
                if (c.getMediaItemAt(i).source == QueueSource.Queue) c.removeMediaItem(i)
            }
        }
    }

    fun clearAll() {
        if (party.blocked()) return
        if (casting) state.value.let { s -> (s.queue.size - 1 downTo s.index + 1).forEach { connect.command("remove", it.toDouble()) } } else withController { c ->
            val cur = c.currentMediaItemIndex
            if (cur + 1 < c.mediaItemCount) c.removeMediaItems(cur + 1, c.mediaItemCount)
            if (cur > 0) c.removeMediaItems(0, cur)
        }
    }

    fun setAutoplay(on: Boolean) {
        library.setAutoplay(on)
        if (!on && radio.state.value == null) withController { c ->
            for (i in c.mediaItemCount - 1 downTo c.currentMediaItemIndex + 1) {
                if (c.getMediaItemAt(i).source == QueueSource.Auto) c.removeMediaItem(i)
            }
        }
    }

    fun toggle() {
        if (party.following.value) {
            if (state.value.playWhenReady || !party.waiting()) toggleLocal()
            return
        }
        if (!routed("toggle")) toggleLocal()
    }

    private fun toggleLocal() = withController { c ->
        if (c.playerError != null) {
            c.prepare()
            c.play()
        } else if (c.isPlaying || c.playWhenReady) c.pause() else {
            if (c.playbackState == Player.STATE_ENDED) c.seekTo(c.currentMediaItemIndex, 0)
            c.play()
        }
    }

    fun next() {
        if (party.blocked()) return
        if (!routed("next")) withController { it.seekToNext() }
    }

    fun previous() {
        if (party.blocked()) return
        if (!routed("previous")) previousLocal()
    }

    private fun previousLocal() = withController { c ->
        if (c.currentPosition > 3000 || !c.hasPreviousMediaItem()) c.seekTo(0) else c.seekToPreviousMediaItem()
    }

    fun seekTo(ms: Long) {
        if (party.blocked()) return
        if (!routed("seek", ms / 1000.0)) withController { it.seekTo(ms) }
    }

    fun skipNextItem() {
        if (party.blocked()) return
        if (!routed("next")) withController { if (it.hasNextMediaItem()) it.seekToNextMediaItem() }
    }

    fun skipPreviousItem() {
        if (party.blocked()) return
        if (!routed("previous")) withController { if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem() }
    }

    fun skipTo(index: Int) {
        if (party.blocked()) return
        if (casting) connect.command("jump", index.toDouble()) else if (remote) Unit else withController { c ->
            c.seekTo(index, 0)
            c.play()
        }
    }

    fun remove(index: Int) {
        if (party.blocked()) return
        if (casting) connect.command("remove", index.toDouble()) else if (remote) Unit else withController { it.removeMediaItem(index) }
    }

    fun move(from: Int, to: Int) {
        if (party.blocked()) return
        if (casting) connect.moveItem(from, to) else if (remote) Unit else withController { it.moveMediaItem(from, to) }
    }

    fun toggleShuffle() {
        if (party.blocked()) return
        if (casting) connect.command("shuffle") else if (remote) Unit else withController { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    }

    fun cycleRepeat() {
        if (party.blocked()) return
        if (casting) connect.command("repeat") else if (remote) Unit else withController { c ->
            c.repeatMode = when (c.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    private fun upcoming(c: MediaController): List<QueueEntry> {
        val tl = c.currentTimeline
        if (tl.isEmpty) return emptyList()
        val out = ArrayList<QueueEntry>()
        var i = tl.getNextWindowIndex(c.currentMediaItemIndex, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
        while (i != C.INDEX_UNSET && out.size < 200) {
            val item = c.getMediaItemAt(i)
            item.track?.let { out.add(QueueEntry(i, item.uid, it, item.source, item.from)) }
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
        }
        return out
    }

    fun release() {
        controller?.release()
        controller = null
    }
}
