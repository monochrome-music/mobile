package st.monochrome.app.playback

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import st.monochrome.core.AutomixSession
import st.monochrome.core.AutomixState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

data class PcmFormat(val sampleRate: Int, val channels: Int)

val Format.pcm: PcmFormat?
    get() = if (pcmEncoding == C.ENCODING_PCM_16BIT && channelCount in 1..2 && sampleRate > 0) PcmFormat(sampleRate, channelCount) else null

class MixSink(private val sink: AudioSink) : ForwardingAudioSink(sink) {
    private enum class Mode { Direct, Mixing, Bridging }

    @Volatile var format: PcmFormat? = null
        private set

    @Volatile var session: AutomixSession? = null
        private set

    private lateinit var handler: Handler
    private var mode = Mode.Direct
    private var config: AudioSink.AudioSinkConfig? = null
    private var nextConfig: AudioSink.AudioSinkConfig? = null
    private var deferred: AudioSink.AudioSinkConfig? = null
    private var blocked = false
    private var leaving = false
    private var unloading = false
    private var live = false
    private var liveEndUs = 0L
    private var floorUs = Long.MIN_VALUE
    private var offsetUs = 0L
    private var shiftUs = 0L
    private var anchorUs = 0L
    private var frames = 0L
    private var requestedPlay = false
    private var pending: ByteBuffer? = null
    private var pendingUs = 0L
    private var scratch = ByteBuffer.allocateDirect(0)
    private var tail = ByteArray(0)

    private val pump = object : Runnable {
        override fun run() {
            if (mode != Mode.Bridging) return
            try {
                bridge()
            } catch (e: Exception) {
                Log.w(TAG, "transition output failed", e)
                hardReset()
            }
            if (mode == Mode.Bridging) handler.postDelayed(this, PUMP_MS)
        }
    }

    fun attach(looper: Looper) {
        handler = Handler(looper)
    }

    fun load(next: AutomixSession) {
        session = next
        handler.post { unloading = false }
    }

    fun unload() {
        handler.post { if (mode == Mode.Direct) session = null else unloading = true }
    }

    fun handover() {
        handler.post { if (mode == Mode.Mixing) leaving = true }
    }

    fun setPlaying(playing: Boolean) {
        handler.post { if (mode == Mode.Bridging) if (playing) sink.play() else sink.pause() }
    }

    fun abort() {
        handler.post { if (mode == Mode.Bridging) hardReset() else leaving = false }
    }

    override fun configure(config: AudioSink.AudioSinkConfig) {
        val next = config.format.pcm
        if (mode == Mode.Bridging) {
            nextConfig = config
            if (next != format) hardReset()
            return
        }
        if (pending != null) deferred = config else apply(config)
    }

    private fun apply(config: AudioSink.AudioSinkConfig) {
        val next = config.format.pcm
        if (next != format) detach()
        sink.configure(config)
        this.config = config
        format = next
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        offsetUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (mode == Mode.Direct && session != null && !blocked) mode = Mode.Mixing
        if (mode == Mode.Mixing && !drain()) return false
        deferred?.let {
            deferred = null
            apply(it)
        }
        if (mode == Mode.Mixing && unloading) detach()
        val current = session
        if (mode == Mode.Direct || current == null) {
            blocked = !sink.handleBuffer(buffer, presentationTimeUs + shiftUs, encodedAccessUnitCount)
            return !blocked
        }
        if (mode == Mode.Bridging) {
            if (!live) {
                live = true
                floorUs = presentationTimeUs
                shiftUs = headUs() - heardUs(current)
                Log.i(TAG, "next track live")
            }
            if (!current.wantsLive() || current.state() == AutomixState.DONE) return false
            val bytes = take(buffer)
            liveEndUs = presentationTimeUs + durationUs(bytes.size)
            current.pushLive(bytes, frameAt(presentationTimeUs))
            return true
        }
        if (!buffer.hasRemaining()) return true
        anchorUs = presentationTimeUs + shiftUs
        frames = 0
        emit(current.process(take(buffer), frameAt(presentationTimeUs)))
        drain()
        return true
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (mode == Mode.Bridging && !live) return AudioSink.CURRENT_POSITION_NOT_SET
        val position = sink.getCurrentPositionUs(sourceEnded)
        return if (position == AudioSink.CURRENT_POSITION_NOT_SET) position else max(floorUs, position - shiftUs)
    }

    override fun play() {
        requestedPlay = true
        sink.play()
    }

    override fun pause() {
        requestedPlay = false
        if (leaving) enterBridge()
        if (mode != Mode.Bridging) sink.pause()
    }

    override fun flush() {
        if (leaving) enterBridge()
        if (mode == Mode.Bridging && !live) return
        val config = nextConfig
        val bridging = mode == Mode.Bridging
        drop()
        sink.flush()
        if (bridging) settlePlayState(config)
    }

    override fun reset() {
        drop()
        sink.reset()
    }

    override fun release() {
        drop()
        sink.release()
    }

    override fun handleDiscontinuity() {
        if (mode != Mode.Bridging) sink.handleDiscontinuity()
    }

    override fun hasPendingData(): Boolean = when (mode) {
        Mode.Bridging -> live && (pending != null || (session?.queued() ?: 0u) > 0u)
        else -> pending != null || sink.hasPendingData()
    }

    override fun isEnded(): Boolean = mode != Mode.Bridging && pending == null && sink.isEnded

    override fun playToEndOfStream() {
        if (mode != Mode.Bridging && drain()) sink.playToEndOfStream()
    }

    private fun enterBridge() {
        leaving = false
        live = false
        nextConfig = null
        mode = Mode.Bridging
        tail = ByteArray(padding(config) * frameBytes())
        handler.post(pump)
    }

    private fun bridge() {
        val current = session ?: return hardReset()
        while (drain()) {
            if (current.state() == AutomixState.DONE && current.queued() == 0u) return if (live) settle() else hardReset()
            val out = current.bridge(BRIDGE_FRAMES.toUInt())
            if (out.isEmpty()) return
            emit(out)
            remember(out)
            shiftUs = headUs() - heardUs(current)
        }
    }

    private fun heardUs(session: AutomixSession): Long = when (session.state()) {
        AutomixState.TAIL, AutomixState.DONE -> liveEndUs - session.queued().toLong() * C.MICROS_PER_SECOND / rate()
        else -> offsetUs + (session.livePosition() * C.MICROS_PER_SECOND).toLong()
    }

    private fun settle() {
        shiftUs = headUs() - liveEndUs
        mode = Mode.Mixing
        val next = nextConfig
        val held = padding(config)
        if (next != null && padding(next) != held) {
            sink.configure(withoutDelay(next))
            if (held > 0) {
                frames -= held
                emit(tail)
            }
        }
        if (next != null) config = next
        nextConfig = null
        if (!requestedPlay) sink.pause()
        Log.i(TAG, "transition finished")
    }

    private fun hardReset() {
        val config = nextConfig
        drop()
        sink.flush()
        settlePlayState(config)
    }

    private fun settlePlayState(next: AudioSink.AudioSinkConfig?) {
        if (next != null) {
            sink.configure(withoutDelay(next))
            config = next
            format = next.format.pcm
        }
        if (requestedPlay) sink.play() else sink.pause()
    }

    private fun detach() {
        session = null
        mode = Mode.Direct
        leaving = false
        unloading = false
    }

    private fun drop() {
        detach()
        blocked = false
        live = false
        deferred = null
        pending = null
        nextConfig = null
        shiftUs = 0
        floorUs = Long.MIN_VALUE
    }

    private fun drain(): Boolean {
        val buffer = pending ?: return true
        if (!sink.handleBuffer(buffer, pendingUs, 1)) return false
        pending = null
        return true
    }

    private fun emit(bytes: ByteArray) {
        if (scratch.capacity() < bytes.size) scratch = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        scratch.clear()
        scratch.put(bytes).flip()
        pending = scratch
        pendingUs = headUs()
        frames += bytes.size / frameBytes()
    }

    private fun remember(bytes: ByteArray) {
        if (tail.isEmpty()) return
        if (bytes.size >= tail.size) {
            bytes.copyInto(tail, 0, bytes.size - tail.size)
        } else {
            tail.copyInto(tail, 0, bytes.size)
            bytes.copyInto(tail, tail.size - bytes.size)
        }
    }

    private fun withoutDelay(config: AudioSink.AudioSinkConfig) =
        AudioSink.AudioSinkConfig.Builder(config.format.buildUpon().setEncoderDelay(0).build())
            .setPreferredBufferSizeOverride(config.preferredBufferSizeOverride)
            .setOutputChannelMapping(config.outputChannelMapping)
            .setTimeline(config.timeline)
            .setMediaPeriodId(config.mediaPeriodId)
            .build()

    private fun take(buffer: ByteBuffer) = ByteArray(buffer.remaining()).also { buffer.get(it) }

    private fun padding(config: AudioSink.AudioSinkConfig?) = config?.format?.encoderPadding?.coerceAtLeast(0) ?: 0

    private fun rate() = format?.sampleRate ?: 44_100

    private fun frameBytes() = (format?.channels ?: 2) * 2

    private fun headUs() = anchorUs + frames * C.MICROS_PER_SECOND / rate()

    private fun durationUs(bytes: Int) = bytes / frameBytes() * C.MICROS_PER_SECOND / rate()

    private fun frameAt(us: Long) = Math.floorDiv((us - offsetUs) * rate() + C.MICROS_PER_SECOND / 2, C.MICROS_PER_SECOND)

    private companion object {
        const val TAG = "Automix"
        const val PUMP_MS = 10L
        const val BRIDGE_FRAMES = 1024
    }
}
