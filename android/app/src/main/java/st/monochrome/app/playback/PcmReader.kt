package st.monochrome.app.playback

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer

private const val LOW_PRIORITY = Process.THREAD_PRIORITY_BACKGROUND + Process.THREAD_PRIORITY_MORE_FAVORABLE

class UnsupportedAudio(message: String) : Exception(message)

class PcmReader(private val context: Context, private val sources: MediaSource.Factory) {
    suspend fun read(item: MediaItem, fromMs: Long, onFormat: (PcmFormat) -> Unit, onPcm: (ByteArray, Long) -> Boolean) {
        val source = sources.createMediaSource(item)
        val control = HandlerThread("automix-control", LOW_PRIORITY).apply { start() }
        val decoding = HandlerThread("automix", LOW_PRIORITY).apply { start() }
        try {
            withContext(Handler(control.looper).asCoroutineDispatcher()) { decode(source, fromMs, control, decoding, onFormat, onPcm) }
        } finally {
            decoding.quitSafely()
            control.quitSafely()
        }
    }

    private suspend fun decode(
        source: MediaSource,
        fromMs: Long,
        control: HandlerThread,
        decoding: HandlerThread,
        onFormat: (PcmFormat) -> Unit,
        onPcm: (ByteArray, Long) -> Boolean,
    ) {
        val done = CompletableDeferred<Unit>()
        val sink = CaptureSink(DefaultAudioSink.Builder(context).build(), done, onFormat, onPcm)
        val player = ExoPlayer.Builder(context) { _, _, _, _, _ -> arrayOf(EagerAudioRenderer(context, sink)) }
            .setLooper(control.looper)
            .setPlaybackLooper(decoding.looper)
            .build()
        try {
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) done.complete(Unit)
                }

                override fun onPlayerError(error: PlaybackException) {
                    done.completeExceptionally(IOException("track could not be read", error))
                }
            })
            player.setMediaSource(source, fromMs)
            player.prepare()
            player.play()
            done.await()
        } finally {
            player.release()
        }
    }
}

private class EagerAudioRenderer(context: Context, private val sink: CaptureSink) :
    MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, null, null, sink) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        val until = SystemClock.elapsedRealtime() + SLICE_MS
        var idle = 0
        while (true) {
            val before = sink.received
            super.render(positionUs, elapsedRealtimeUs)
            idle = if (sink.received == before) idle + 1 else 0
            if (sink.finished || isEnded || idle > MAX_IDLE || SystemClock.elapsedRealtime() >= until) return
            if (idle > 0) SystemClock.sleep(1)
        }
    }

    private companion object {
        const val SLICE_MS = 40L
        const val MAX_IDLE = 5
    }
}

private class CaptureSink(
    sink: AudioSink,
    private val done: CompletableDeferred<Unit>,
    private val onFormat: (PcmFormat) -> Unit,
    private val onPcm: (ByteArray, Long) -> Boolean,
) : ForwardingAudioSink(sink) {
    private var format: PcmFormat? = null
    private var offsetUs = 0L
    private var positionUs = AudioSink.CURRENT_POSITION_NOT_SET
    private var ended = false

    var received = 0L
        private set

    val finished get() = done.isCompleted

    override fun configure(config: AudioSink.AudioSinkConfig) {
        val next = config.format.pcm
        attempt {
            if (next == null || (format != null && format != next)) throw UnsupportedAudio("unsupported audio format")
            if (format == null) onFormat(next)
        }
        format = next
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        offsetUs = outputStreamOffsetUs
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val f = format ?: return true
        if (done.isCompleted) return false
        val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val frame = Math.floorDiv((presentationTimeUs - offsetUs) * f.sampleRate + C.MICROS_PER_SECOND / 2, C.MICROS_PER_SECOND)
        received += bytes.size
        attempt { if (!onPcm(bytes, frame)) done.complete(Unit) }
        positionUs = presentationTimeUs + bytes.size / (2 * f.channels) * C.MICROS_PER_SECOND / f.sampleRate
        return true
    }

    private fun attempt(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            done.completeExceptionally(e)
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long = positionUs

    override fun hasPendingData(): Boolean = positionUs != AudioSink.CURRENT_POSITION_NOT_SET && !ended

    override fun isEnded(): Boolean = ended

    override fun playToEndOfStream() {
        ended = true
    }

    override fun flush() {
        positionUs = AudioSink.CURRENT_POSITION_NOT_SET
        ended = false
    }

    override fun play() = Unit

    override fun pause() = Unit

    override fun handleDiscontinuity() = Unit
}
