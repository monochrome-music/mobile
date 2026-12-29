package st.monochrome.app.playback

import android.content.Context
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.NumberFormat
import st.monochrome.app.R
import st.monochrome.app.data.Track
import st.monochrome.core.replayGainInfo
import st.monochrome.core.replayGainScale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class ReplayGainMode(val key: String, @StringRes val label: Int) {
    Off("off", R.string.replaygain_mode_off),
    Track("track", R.string.replaygain_mode_track),
    Album("album", R.string.replaygain_mode_album),
}

enum class PreloadMode(val key: String, @StringRes val label: Int) {
    Start("start", R.string.playback_settings_preload_start),
    Half("half", R.string.playback_settings_preload_half),
    Off("off", R.string.playback_settings_preload_off),
}

data class PlaybackConfig(
    val speed: Float = 1f,
    val preservePitch: Boolean = true,
    val crossfade: Boolean = false,
    val crossfadeSeconds: Int = 5,
    val automix: Boolean = false,
    val automixMode: AutomixMode = AutomixMode.Auto,
    val automixTempo: Boolean = true,
    val gapless: Boolean = true,
    val replayGain: ReplayGainMode = ReplayGainMode.Track,
    val preamp: Float = 3f,
    val preload: PreloadMode = PreloadMode.Start,
    val preloadMobile: Boolean = false,
    val hiRes: Boolean = false,
)

class PlaybackSettings private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<PlaybackConfig> = _state.asStateFlow()

    private fun load() = PlaybackConfig(
        speed = prefs.getFloat("speed", 1f).coerceIn(MIN_SPEED, MAX_SPEED),
        preservePitch = prefs.getBoolean("preservePitch", true),
        crossfade = prefs.getBoolean("crossfade", false),
        crossfadeSeconds = prefs.getInt("crossfadeSeconds", 5),
        automix = prefs.getBoolean("automix", false),
        automixMode = AutomixMode.entries.firstOrNull { it.key == prefs.getString("automixStyle", null) } ?: AutomixMode.Auto,
        automixTempo = prefs.getBoolean("automixTempoMatch", true),
        gapless = prefs.getBoolean("gapless", true),
        replayGain = ReplayGainMode.entries.firstOrNull { it.key == prefs.getString("replayGain", null) } ?: ReplayGainMode.Track,
        preamp = prefs.getFloat("preamp", 3f),
        preload = PreloadMode.entries.firstOrNull { it.key == prefs.getString("preload", null) } ?: PreloadMode.Start,
        preloadMobile = prefs.getBoolean("preloadMobile", false),
        hiRes = prefs.getBoolean("hiRes", false),
    )

    fun update(change: (PlaybackConfig) -> PlaybackConfig) {
        val c = change(_state.value)
        _state.value = c
        prefs.edit()
            .putFloat("speed", c.speed)
            .putBoolean("preservePitch", c.preservePitch)
            .putBoolean("crossfade", c.crossfade)
            .putInt("crossfadeSeconds", c.crossfadeSeconds)
            .putBoolean("automix", c.automix)
            .putString("automixStyle", c.automixMode.key)
            .putBoolean("automixTempoMatch", c.automixTempo)
            .putBoolean("gapless", c.gapless)
            .putString("replayGain", c.replayGain.key)
            .putFloat("preamp", c.preamp)
            .putString("preload", c.preload.key)
            .putBoolean("preloadMobile", c.preloadMobile)
            .putBoolean("hiRes", c.hiRes)
            .apply()
    }

    companion object {
        const val MIN_SPEED = 0.25f
        const val MAX_SPEED = 4f
        val CROSSFADE_OPTIONS = listOf(1, 2, 3, 4, 5, 6, 8, 10, 12)

        @Volatile private var instance: PlaybackSettings? = null

        fun get(context: Context): PlaybackSettings =
            instance ?: synchronized(this) { instance ?: PlaybackSettings(context.applicationContext).also { instance = it } }

        fun speedLabel(s: Float): String {
            val r = Math.round(s * 100) / 100f
            return NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(r) + "x"
        }
    }
}

object SleepTimer {
    const val FADE_MS = 20_000L

    data class State(val endsAt: Long? = null, val atTrackEnd: Boolean = false) {
        val active get() = endsAt != null || atTrackEnd
        fun remainingMs(now: Long = SystemClock.elapsedRealtime()) = endsAt?.let { (it - now).coerceAtLeast(0) } ?: 0
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun set(minutes: Int) {
        _state.value = State(endsAt = SystemClock.elapsedRealtime() + minutes * 60_000L)
    }

    fun setTrackEnd() {
        _state.value = State(atTrackEnd = true)
    }

    fun extend(minutes: Int) {
        val e = _state.value.endsAt ?: return set(minutes)
        _state.value = State(endsAt = e + minutes * 60_000L)
    }

    fun cancel() {
        _state.value = State()
    }

    fun consumeTrackEnd(): Boolean {
        if (!_state.value.atTrackEnd) return false
        cancel()
        return true
    }
}

class PlaybackAudio(
    private val context: Context,
    private val player: ExoPlayer,
    private val sources: MediaSource.Factory,
    private val scope: CoroutineScope,
    mixSink: MixSink,
    hidden: (Track) -> Boolean,
    following: StateFlow<Boolean>,
    private val onEnd: () -> Unit,
) {
    private val settings = PlaybackSettings.get(context)
    private var config = settings.state.value
    private var gain = 1f
    private var sleepFade = 1f
    private var fadeIn = 1f
    private var fader: ExoPlayer? = null
    private var faderUid: String? = null
    private var faderGain = 1f
    private var fading = false
    private var selfSeek = false
    private var fadeJob: Job? = null
    private var gapJob: Job? = null
    private val jobs = ArrayList<Job>()
    private val automix = Automix(context, player, mixSink, sources, scope, { gainFor(it).coerceIn(0f, 1f) }, hidden, onEnd)

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (!selfSeek) finishFade()
            selfSeek = false
            dropFader()
            automix.onTransition(mediaItem)
            refreshGain()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) refreshGain()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (automix.selfSeek) return
            if (reason == Player.DISCONTINUITY_REASON_SEEK && !selfSeek) {
                finishFade()
                dropFader()
            }
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_REMOVE) {
                automix.interrupt()
                applyVolume()
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED)) {
                automix.setPlaying(player.playWhenReady && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE)
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            gapJob?.cancel()
            if (!playWhenReady) finishFade()
            if (playWhenReady || reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) return
            if (SleepTimer.consumeTrackEnd()) {
                onEnd()
                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
            } else if (!config.gapless) {
                gapJob = scope.launch {
                    delay(GAP_MS)
                    player.play()
                }
            }
        }
    }

    init {
        player.addListener(listener)
        jobs += scope.launch {
            combine(settings.state, following) { s, f -> if (f) s.copy(speed = 1f) else s }.collect {
                val reopen = config.hiRes != it.hiRes
                config = it
                apply()
                if (reopen) reopenDecoder()
            }
        }
        jobs += scope.launch { SleepTimer.state.collectLatest(::runSleep) }
        jobs += scope.launch {
            while (isActive) {
                tick()
                delay(if (faderUid != null) 20 else if (automix.busy) 40 else 250)
            }
        }
    }

    private fun apply() {
        val c = config
        val params = PlaybackParameters(c.speed, if (c.preservePitch) 1f else c.speed)
        if (player.playbackParameters != params) player.playbackParameters = params
        fader?.playbackParameters = params
        player.pauseAtEndOfMediaItems = SleepTimer.state.value.atTrackEnd || !c.gapless
        if (!c.crossfade) {
            finishFade()
            dropFader()
        }
        automix.configure(c)
        refreshGain()
    }

    private fun reopenDecoder() {
        finishFade()
        dropFader()
        automix.interrupt()
        applyVolume()
        if (player.playbackState != Player.STATE_BUFFERING && player.playbackState != Player.STATE_READY) return
        player.stop()
        player.prepare()
    }

    private suspend fun runSleep(s: SleepTimer.State) {
        player.pauseAtEndOfMediaItems = s.atTrackEnd || !config.gapless
        if (s.atTrackEnd) {
            finishFade()
            dropFader()
        }
        val end = s.endsAt
        if (end == null) {
            sleepFade = 1f
            applyVolume()
            return
        }
        while (true) {
            val left = end - SystemClock.elapsedRealtime()
            sleepFade = if (left < SleepTimer.FADE_MS) left.coerceAtLeast(0) / SleepTimer.FADE_MS.toFloat() else 1f
            applyVolume()
            if (left <= 0) {
                player.pause()
                SleepTimer.cancel()
                return
            }
            delay(100)
        }
    }

    private fun refreshGain() {
        gain = player.currentMediaItem?.let(::gainFor) ?: 1f
        applyVolume()
    }

    private fun gainFor(item: MediaItem): Float = if (config.replayGain == ReplayGainMode.Off) 1f else runCatching {
        replayGainScale(replayGainInfo(item.mediaId), config.replayGain.key, config.preamp.toDouble()).toFloat()
    }.getOrDefault(1f)

    private fun applyVolume() {
        player.volume = ((automix.level ?: gain) * sleepFade * fadeIn).coerceIn(0f, 1f)
    }

    private fun tick() {
        val level = automix.level
        automix.tick(fading, SleepTimer.state.value.atTrackEnd)
        if (automix.level != level) applyVolume()
        if (fading) return
        if (automix.holding) return dropFader()
        val c = config
        val item = player.currentMediaItem
        val dur = player.duration
        if (!c.crossfade || item == null || !player.isPlaying || SleepTimer.state.value.atTrackEnd ||
            player.repeatMode == Player.REPEAT_MODE_ONE || !player.hasNextMediaItem() || dur == C.TIME_UNSET
        ) return dropFader()
        val fadeMs = (c.crossfadeSeconds * 1000L * c.speed).toLong()
        if (dur < fadeMs * 2) return dropFader()
        val start = dur - fadeMs
        val pos = player.currentPosition
        val f = fader
        when {
            pos < start - PREWARM_MS -> dropFader()
            pos < start -> if (faderUid != item.uid) prewarm(item, start)
            f != null && faderUid == item.uid && f.playbackState == Player.STATE_READY && pos - start < 400 -> begin(f, fadeMs / c.speed)
            else -> dropFader()
        }
    }

    private fun prewarm(item: MediaItem, at: Long) {
        dropFader()
        val f = ExoPlayer.Builder(context, DspRenderersFactory(context))
            .setMediaSourceFactory(sources)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
            .build()
        if (player.audioSessionId != C.AUDIO_SESSION_ID_UNSET) f.audioSessionId = player.audioSessionId
        f.playbackParameters = player.playbackParameters
        f.volume = 0f
        f.setMediaItem(item, at)
        f.prepare()
        fader = f
        faderUid = item.uid
    }

    private fun begin(f: ExoPlayer, durationMs: Float) {
        fading = true
        faderGain = gain * sleepFade
        f.volume = faderGain
        f.play()
        fadeIn = 0f
        applyVolume()
        selfSeek = true
        onEnd()
        player.seekToNextMediaItem()
        val started = SystemClock.elapsedRealtime()
        fadeJob = scope.launch {
            while (isActive) {
                val t = ((SystemClock.elapsedRealtime() - started) / durationMs).coerceIn(0f, 1f)
                fadeIn = sin(t * PI / 2).toFloat()
                f.volume = (faderGain * sleepFade * cos(t * PI / 2)).toFloat().coerceIn(0f, 1f)
                applyVolume()
                if (t >= 1f) break
                delay(30)
            }
            finishFade()
        }
    }

    private fun finishFade() {
        selfSeek = false
        if (!fading) return
        fading = false
        fadeJob?.cancel()
        fadeJob = null
        fadeIn = 1f
        releaseFader()
        applyVolume()
    }

    private fun dropFader() {
        if (fading) return
        releaseFader()
    }

    private fun releaseFader() {
        fader?.release()
        fader = null
        faderUid = null
    }

    fun release() {
        jobs.forEach { it.cancel() }
        gapJob?.cancel()
        fading = false
        fadeJob?.cancel()
        releaseFader()
        player.removeListener(listener)
        automix.release()
    }

    private companion object {
        const val PREWARM_MS = 5_000L
        const val GAP_MS = 400L
    }
}
