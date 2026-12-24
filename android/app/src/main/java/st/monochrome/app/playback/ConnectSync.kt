package st.monochrome.app.playback

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import st.monochrome.app.AppContainer
import st.monochrome.core.ConnectPlayback

class ConnectSync(private val player: Player, private val container: AppContainer, private val scope: CoroutineScope) : ConnectReceiver {
    private val connect = container.connect
    private var applyingUntil = 0L
    private var wasPlaying = false
    private var lastId: String? = null
    private var lastIndex = -1

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = onPlayerEvents(events)
    }

    fun attach() {
        player.addListener(listener)
        connect.receiver = this
        scope.launch { connect.casting.map { it != null }.distinctUntilChanged().collect { if (it) player.stop() } }
        scope.launch {
            while (true) {
                delay(10_000)
                if (player.isPlaying && connect.active && connect.casting.value == null) snapshot()?.let { connect.report(it, false) }
            }
        }
    }

    fun detach() {
        player.removeListener(listener)
        if (connect.receiver === this) connect.receiver = null
    }

    private fun onPlayerEvents(events: Player.Events) {
        val playing = player.playWhenReady
        val id = player.currentMediaItem?.track?.id
        val index = player.currentMediaItemIndex
        val changed = playing != wasPlaying || id != lastId || index != lastIndex ||
            events.containsAny(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED)
        val started = playing && !wasPlaying
        wasPlaying = playing
        lastId = id
        lastIndex = index
        if (connect.casting.value != null) {
            if (started) {
                val p = snapshot()
                player.pause()
                player.stop()
                if (p != null) connect.playLocal(p, "${player.currentMediaItem?.uid}:$index")
            }
            return
        }
        if (!changed || SystemClock.uptimeMillis() < applyingUntil) return
        val p = snapshot() ?: return
        connect.report(p, started && !connect.active)
    }

    override fun snapshot(): ConnectPlayback? {
        val track = player.currentMediaItem?.track ?: return null
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: track.durationMs
        return ConnectPlayback(
            track = track,
            queue = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).track },
            index = player.currentMediaItemIndex.coerceAtLeast(0).toUInt(),
            position = player.currentPosition / 1000.0,
            duration = dur / 1000.0,
            playing = player.playWhenReady,
            volume = player.volume.toDouble(),
            shuffle = player.shuffleModeEnabled,
            repeat = when (player.repeatMode) {
                Player.REPEAT_MODE_ALL -> 1
                Player.REPEAT_MODE_ONE -> 2
                else -> 0
            },
        )
    }

    private fun applying() {
        applyingUntil = SystemClock.uptimeMillis() + 1500
    }

    override fun onTakeover(playback: ConnectPlayback, play: Boolean) {
        val queue = playback.queue.ifEmpty { listOfNotNull(playback.track) }.filter { container.offline.canPlay(it) }
        if (queue.isEmpty()) return
        val target = playback.queue.getOrNull(playback.index.toInt())?.id ?: playback.track?.id
        val start = queue.indexOfFirst { it.id == target }.coerceAtLeast(0)
        val quality = container.streaming.now
        applying()
        container.radio.set(null)
        player.shuffleModeEnabled = playback.shuffle
        player.repeatMode = when (playback.repeat) {
            1 -> Player.REPEAT_MODE_ALL
            2 -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        player.setMediaItems(queue.map { it.toMediaItem(quality) }, start, (playback.position * 1000).toLong().coerceAtLeast(0))
        player.prepare()
        player.playWhenReady = play
        scope.launch {
            delay(1600)
            snapshot()?.let { connect.report(it, false) }
        }
    }

    override fun onRelease() {
        applying()
        player.pause()
    }

    override fun onCommand(action: String, value: Double?) {
        when (action) {
            "play" -> player.play()
            "pause" -> player.pause()
            "toggle" -> if (player.playWhenReady) player.pause() else {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(player.currentMediaItemIndex, 0)
                if (player.playerError != null || player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
            "next" -> player.seekToNext()
            "previous" -> if (player.currentPosition > 3000 || !player.hasPreviousMediaItem()) player.seekTo(0) else player.seekToPreviousMediaItem()
            "seek" -> value?.let { player.seekTo((it * 1000).toLong().coerceAtLeast(0)) }
            "volume" -> value?.let { player.volume = it.toFloat().coerceIn(0f, 1f) }
        }
    }
}
