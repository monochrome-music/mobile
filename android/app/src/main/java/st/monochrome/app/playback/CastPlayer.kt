package st.monochrome.app.playback

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import st.monochrome.app.data.StreamQuality
import st.monochrome.core.CastStatus
import st.monochrome.core.Track
import kotlin.math.roundToInt

class CastPlayer(private val connect: DeviceConnect, private val quality: () -> StreamQuality) : SimpleBasePlayer(Looper.getMainLooper()) {
    private var shown = emptyMap<String, MediaItem>()
    private var last: CastStatus? = connect.casting.value

    fun update() {
        last = connect.casting.value ?: return
        invalidateState()
    }

    override fun getState(): State {
        val base = State.Builder().setAvailableCommands(COMMANDS).setDeviceInfo(DEVICE)
        val status = last ?: return base.build()
        val p = status.playback
        val current = p.track ?: return base.build()
        val at = p.index.toInt()
        val window = listOf(at - 1 to p.queue.getOrNull(at - 1), at to current, at + 1 to p.queue.getOrNull(at + 1))
            .mapNotNull { (i, t) -> t?.let { i to it } }
        val items = window.associate { (i, t) -> "$i:${t.id}" to item("$i:${t.id}", t) }
        shown = items
        val waiting = status.connecting || status.buffering
        val passed = if (p.playing && !waiting) (System.currentTimeMillis() - status.atMs).coerceAtLeast(0) else 0
        val duration = (p.duration * 1000).toLong().takeIf { it > 0 } ?: current.durationMs.toLong()
        val position = ((p.position * 1000).toLong() + passed).coerceAtLeast(0).let { if (duration > 0) it.coerceAtMost(duration) else it }
        return base
            .setPlaylist(window.map { (i, t) ->
                val key = "$i:${t.id}"
                val length = if (i == at) duration else t.durationMs.toLong()
                MediaItemData.Builder(key).setMediaItem(items.getValue(key)).setIsSeekable(true)
                    .setDurationUs(if (length > 0) length * 1000 else C.TIME_UNSET).build()
            })
            .setCurrentMediaItemIndex(window.indexOfFirst { it.first == at })
            .setPlaybackState(if (waiting) Player.STATE_BUFFERING else Player.STATE_READY)
            .setPlayWhenReady(p.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setContentPositionMs(position)
            .setDeviceVolume((p.volume * STEPS).roundToInt().coerceIn(0, STEPS))
            .build()
    }

    private fun item(key: String, track: Track): MediaItem = shown[key] ?: track.toMediaItem(quality())

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) = send(if (playWhenReady) "play" else "pause")

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) = when (seekCommand) {
        Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> send("next")
        Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> send("previous")
        else -> send("seek", positionMs.coerceAtLeast(0) / 1000.0)
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int) = send("volume", deviceVolume.toDouble() / STEPS)

    override fun handleIncreaseDeviceVolume(flags: Int) = nudge(1)

    override fun handleDecreaseDeviceVolume(flags: Int) = nudge(-1)

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    private fun nudge(by: Int): ListenableFuture<*> {
        val volume = last?.playback?.volume ?: return Futures.immediateVoidFuture()
        return send("volume", (volume + by.toDouble() / STEPS).coerceIn(0.0, 1.0))
    }

    private fun send(action: String, value: Double? = null): ListenableFuture<*> {
        if (connect.casting.value != null) connect.command(action, value)
        return Futures.immediateVoidFuture()
    }

    private companion object {
        const val STEPS = 20
        val DEVICE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(STEPS).build()
        val COMMANDS: Player.Commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_RELEASE,
        ).build()
    }
}
