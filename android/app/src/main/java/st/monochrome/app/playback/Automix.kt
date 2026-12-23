package st.monochrome.app.playback

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import st.monochrome.app.R
import st.monochrome.app.data.Track
import st.monochrome.app.data.isPodcast
import st.monochrome.core.AutomixAnalyzer
import st.monochrome.core.AutomixCache
import st.monochrome.core.AutomixDeck
import st.monochrome.core.AutomixMoment
import st.monochrome.core.AutomixOptions
import st.monochrome.core.AutomixSession
import st.monochrome.core.AutomixState
import st.monochrome.core.AutomixStyle
import st.monochrome.core.automixFitsBudget
import st.monochrome.core.automixPlan
import st.monochrome.core.automixSession
import st.monochrome.core.automixShouldPrepare
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class AutomixMode(val key: String, @StringRes val label: Int, val style: AutomixStyle) {
    Auto("auto", R.string.playback_settings_automix_style_auto, AutomixStyle.AUTO),
    Smooth("smooth", R.string.playback_settings_automix_style_smooth, AutomixStyle.SMOOTH),
    Quick("quick", R.string.playback_settings_automix_style_quick, AutomixStyle.QUICK),
}

class Automix(
    context: Context,
    private val player: ExoPlayer,
    private val sink: MixSink,
    sources: MediaSource.Factory,
    private val scope: CoroutineScope,
    private val gainOf: (MediaItem) -> Float,
    private val hidden: (Track) -> Boolean,
    private val onEnd: () -> Unit,
) {
    private class PermanentFailure(message: String) : Exception(message)

    private class Mix(val a: MediaItem, val b: MediaItem) {
        val key = "${a.mediaId}>${b.mediaId}"
        var work: Job? = null
        var session: AutomixSession? = null
        var gainA = 1f
        var gainB = 1f
        var bridging = false
        var closing = false
    }

    private val cache = AutomixCache(File(context.cacheDir, "automix").path)
    private val reader = PcmReader(context, sources)
    private val failedPairs = HashSet<String>()
    private var mix: Mix? = null
    private var resting = false
    private var config = PlaybackConfig()
    private var riddenAt = 0L

    var selfSeek = false
        private set

    var level: Float? = null
        private set

    val holding: Boolean
        get() = mix?.let { it.session != null && !it.closing } == true

    val busy: Boolean
        get() = mix?.let { it.session != null && (engaged(it) || it.closing || level != max(it.gainA, it.gainB)) } == true

    fun configure(next: PlaybackConfig) {
        val old = config
        config = next
        val current = mix ?: return
        val replan = old.automixMode != next.automixMode || old.automixTempo != next.automixTempo ||
            old.crossfadeSeconds != next.crossfadeSeconds || old.replayGain != next.replayGain || old.preamp != next.preamp
        if (!next.automix || next.speed != 1f || (replan && !engaged(current))) cancel("settings")
        else if (replan) {
            current.gainA = gainOf(current.a)
            current.gainB = gainOf(current.b)
        }
    }

    fun setPlaying(playing: Boolean) = sink.setPlaying(playing)

    fun interrupt() {
        resting = false
        val current = mix ?: return
        current.work?.cancel()
        if (current.bridging) sink.abort()
        current.session?.cancel()
        sink.unload()
        clear()
    }

    fun onTransition(item: MediaItem?) {
        val current = mix
        if (current == null) {
            resting = false
            return
        }
        if (item?.uid != current.b.uid) return interrupt()
        resting = false
        if (!current.bridging && !engaged(current)) interrupt()
    }

    fun cancel(reason: String) {
        val current = mix ?: return
        if (current.bridging) return
        Log.i(TAG, "cancelled: $reason")
        current.work?.cancel()
        val session = current.session ?: return clear()
        session.cancel()
        current.closing = true
    }

    fun tick(crossfading: Boolean, stopsAtEnd: Boolean) {
        val current = mix
        if (current == null) {
            maybePrepare(crossfading, stopsAtEnd)
            return
        }
        if (!current.bridging && !current.closing) {
            val next = nextItem()
            val arrived = player.currentMediaItem?.uid == current.b.uid
            val stale = !arrived && (player.currentMediaItem?.uid != current.a.uid || next?.uid != current.b.uid)
            if (stale || stopsAtEnd || (crossfading && !engaged(current))) return cancel("stale")
        }
        val session = current.session ?: return
        if (sink.session !== session) return clear()
        val state = session.state()
        if (state == AutomixState.FAILED && !current.closing) {
            Log.i(TAG, "transition unavailable, using the normal ending")
            resting = true
            current.closing = true
        }
        if (state == AutomixState.DONE) current.closing = true
        if (state == AutomixState.ACTIVE && (session.handoverDue() || aboutToEnd(current))) handover(current, session)
        ride(current, session)
    }

    fun release() = interrupt()

    private fun engaged(mix: Mix) = mix.bridging || when (mix.session?.state()) {
        AutomixState.ENGAGING, AutomixState.ACTIVE, AutomixState.HANDOVER, AutomixState.HANDOFF, AutomixState.TAIL, AutomixState.DONE -> true
        else -> false
    }

    private fun aboutToEnd(mix: Mix) =
        player.currentMediaItem?.uid == mix.b.uid || player.duration - player.currentPosition < FORCE_HANDOVER_MS

    private fun handover(mix: Mix, session: AutomixSession) {
        val index = if (player.currentMediaItem?.uid == mix.b.uid) player.currentMediaItemIndex else player.nextMediaItemIndex
        if (index == C.INDEX_UNSET) return cancel("no next track")
        val seconds = session.handover() ?: return
        mix.bridging = true
        sink.handover()
        if (player.currentMediaItem?.uid != mix.b.uid) onEnd()
        selfSeek = true
        player.seekTo(index, (seconds * 1000).toLong())
        selfSeek = false
        Log.i(TAG, "handover at %.2fs".format(seconds))
    }

    private fun ride(mix: Mix, session: AutomixSession) {
        val target = if (!mix.closing) max(mix.gainA, mix.gainB) else if (mix.bridging) mix.gainB else mix.gainA
        val from = level ?: mix.gainA
        val now = SystemClock.elapsedRealtime()
        val step = max(abs(mix.gainA - mix.gainB), MIN_RIDE) * (now - riddenAt).coerceIn(0, MAX_STEP_MS) / RIDE_MS
        riddenAt = now
        val next = if (abs(target - from) <= step) target else if (target > from) from + step else from - step
        level = next
        val divisor = max(next, 1e-4f)
        session.setGains(mix.gainA / divisor, mix.gainB / divisor)
        if (mix.closing && next == target && session.idle()) {
            sink.unload()
            clear()
        }
    }

    private fun clear() {
        mix = null
        level = null
    }

    private fun nextItem(): MediaItem? = player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let(player::getMediaItemAt)

    private fun eligible(item: MediaItem?): Boolean {
        val track = item?.track ?: return false
        return !track.isPodcast && !hidden(track)
    }

    private fun maybePrepare(crossfading: Boolean, stopsAtEnd: Boolean) {
        if (!config.automix || resting || player.repeatMode == Player.REPEAT_MODE_ONE || sink.session != null) return
        val a = player.currentMediaItem ?: return
        val b = nextItem() ?: return
        val duration = player.duration
        if (duration == C.TIME_UNSET || "${a.mediaId}>${b.mediaId}" in failedPairs) return
        val moment = AutomixMoment(
            trackId = a.mediaId,
            nextId = b.mediaId,
            eligible = eligible(a),
            nextEligible = eligible(b),
            playing = player.isPlaying,
            crossfading = crossfading,
            sleepAtTrackEnd = stopsAtEnd,
            speed = config.speed,
            position = player.currentPosition / 1000.0,
            duration = duration / 1000.0,
        )
        if (!automixShouldPrepare(moment)) return
        val next = Mix(a, b)
        mix = next
        next.work = scope.launch {
            try {
                prepare(next, duration)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "transition unavailable: ${e.message}")
                if (e is PermanentFailure || e is UnsupportedAudio) failedPairs.add(next.key)
                if (mix === next) {
                    clear()
                    resting = true
                }
            }
        }
    }

    private suspend fun prepare(mix: Mix, durationMs: Long) {
        val format = sink.format ?: throw UnsupportedAudio("output is not 16-bit stereo")
        val lengthB = mix.b.mediaMetadata.durationMs ?: 0
        for (ms in listOf(durationMs, lengthB)) {
            if (ms > 0 && !automixFitsBudget(ms / 1000.0, format.sampleRate.toUInt(), format.channels.toUInt())) throw PermanentFailure("track too long to analyse")
        }
        val b = analysis(mix.b, format, lengthB)
        val a = analysis(mix.a, format, durationMs)
        mix.gainA = gainOf(mix.a)
        mix.gainB = gainOf(mix.b)
        val options = AutomixOptions(
            style = config.automixMode.style,
            tempoMatch = config.automixTempo,
            crossfadeSeconds = config.crossfadeSeconds.toDouble(),
            position = position(),
            gainA = mix.gainA,
            gainB = mix.gainB,
        )
        val rate = format.sampleRate.toUInt()
        val plan = withContext(Dispatchers.Default) { automixPlan(a, b, options, rate) } ?: throw PermanentFailure("no viable transition")
        if (plan.aStart - position() < PLAN_LEAD) throw IllegalStateException("plan too close")
        val session = automixSession(plan.bytes, rate, format.channels.toUInt()) ?: throw PermanentFailure("plan unreadable")
        load(session, 1u, mix.b, plan.deckB, format)
        load(session, 0u, mix.a, plan.deckA, format)
        if (position() > plan.aStart - PLAN_EXPIRY) throw IllegalStateException("plan expired")
        session.setGains(1f, mix.gainB / max(mix.gainA, 1e-4f))
        if (!session.arm()) throw IllegalStateException("decks incomplete")
        mix.session = session
        sink.load(session)
        Log.i(TAG, "%s at %.1fs to %.1fs, %.1fs, %d bars, matched %b".format(plan.technique, plan.aStart, plan.bStart, plan.duration, plan.bars.toInt(), plan.beatmatched))
    }

    private fun position() = player.currentPosition / 1000.0

    private suspend fun analysis(item: MediaItem, format: PcmFormat, expectedMs: Long): ByteArray {
        withContext(Dispatchers.IO) { cache.get(item.mediaId) }?.let { return it }
        val started = System.nanoTime()
        val analyzer = AutomixAnalyzer(format.sampleRate.toUInt(), format.channels.toUInt())
        val batch = ByteArrayOutputStream(BATCH_BYTES * 2)
        var bytes = 0L
        reader.read(item, 0, { requireSame(it, format) }) { pcm, _ ->
            batch.write(pcm)
            bytes += pcm.size
            if (batch.size() >= BATCH_BYTES) {
                analyzer.push(batch.toByteArray())
                batch.reset()
            }
            true
        }
        if (batch.size() > 0) withContext(Dispatchers.Default) { analyzer.push(batch.toByteArray()) }
        val ms = bytes * 1000 / (2L * format.channels * format.sampleRate)
        if (expectedMs > 0 && abs(ms - expectedMs) > max(2000L, expectedMs / 50)) throw PermanentFailure("decoded audio does not match the playing stream")
        val result = withContext(Dispatchers.Default) { analyzer.finish() } ?: throw IllegalStateException("analysis failed")
        withContext(Dispatchers.IO) { cache.put(item.mediaId, result) }
        Log.i(TAG, "analysed ${ms / 1000}s in ${(System.nanoTime() - started) / 1_000_000}ms")
        return result
    }

    private suspend fun load(session: AutomixSession, deck: UInt, item: MediaItem, window: AutomixDeck, format: PcmFormat) {
        if (window.frames <= 0) throw IllegalStateException("empty deck window")
        session.reserve(deck, window)
        val frameBytes = 2 * format.channels
        val slack = format.sampleRate / 10L
        var next = 0L
        reader.read(item, (window.start * 1000 / format.sampleRate - PREROLL_MS).coerceAtLeast(0), { requireSame(it, format) }) { pcm, frame ->
            if (next == 0L && frame > window.start) {
                if (frame - window.start > slack) throw IllegalStateException("decks incomplete")
                next = min(frame - window.start, window.frames)
                session.write(deck, 0uL, ByteArray((next * frameBytes).toInt()))
            }
            val skip = if (next == 0L) max(0L, window.start - frame) else 0L
            val count = min(pcm.size / frameBytes - skip, window.frames - next)
            if (count > 0) {
                val from = (skip * frameBytes).toInt()
                session.write(deck, next.toULong(), pcm.copyOfRange(from, from + (count * frameBytes).toInt()))
                next += count
            }
            next < window.frames
        }
        if (next < window.frames) {
            if (window.frames - next > slack) throw IllegalStateException("decks incomplete")
            session.write(deck, next.toULong(), ByteArray(((window.frames - next) * frameBytes).toInt()))
        }
    }

    private fun requireSame(found: PcmFormat, wanted: PcmFormat) {
        if (found != wanted) throw UnsupportedAudio("tracks have different audio formats")
    }

    private companion object {
        const val TAG = "Automix"
        const val PLAN_LEAD = 9.0
        const val PLAN_EXPIRY = 1.0
        const val FORCE_HANDOVER_MS = 1500L
        const val MAX_STEP_MS = 60L
        const val BATCH_BYTES = 128 * 1024
        const val PREROLL_MS = 500L
        const val RIDE_MS = 4000f
        const val MIN_RIDE = 0.05f
    }
}
