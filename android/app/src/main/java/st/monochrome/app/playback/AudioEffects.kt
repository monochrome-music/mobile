package st.monochrome.app.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import st.monochrome.core.AutoEqCurves
import st.monochrome.core.CrossfeedLevel
import st.monochrome.core.Dsp
import st.monochrome.core.DspSettings
import st.monochrome.core.EqProfile
import st.monochrome.core.FilterKind
import st.monochrome.core.dspEngine

class DspBand(val freq: Double, val gain: Double, val q: Double, val kind: FilterKind)

class DspParams(
    val mono: Boolean = false,
    val crossfeed: Boolean = false,
    val cutoff: Double = 700.0,
    val crossGain: Double = 0.0,
    val directGain: Double = 1.0,
    val delayMs: Double = 0.3,
    val width: Boolean = false,
    val mid: Double = 1.0,
    val side: Double = 1.0,
    val eq: Boolean = false,
    val preamp: Double = 1.0,
    val bands: List<DspBand> = emptyList(),
) {
    val active get() = mono || crossfeed || width || eq

    companion object {
        fun from(s: DspSettings): DspParams {
            val (cutoff, db, delayMs) = when (s.crossfeedLevel) {
                CrossfeedLevel.LOW -> Triple(500.0, -6.0, 0.2)
                CrossfeedLevel.MEDIUM -> Triple(700.0, -4.5, 0.3)
                CrossfeedLevel.HIGH -> Triple(1000.0, -3.0, 0.4)
            }
            val cross = 10.0.pow(db / 20)
            return DspParams(
                mono = s.mono,
                crossfeed = s.spatialEnabled && s.crossfeedEnabled,
                cutoff = cutoff,
                crossGain = cross,
                directGain = 1 - cross * 0.5,
                delayMs = delayMs,
                width = s.spatialEnabled && s.widthEnabled && abs(s.width - 1) > 0.001,
                mid = 2 - s.width,
                side = s.width,
                eq = s.eqEnabled,
                preamp = 10.0.pow(s.preamp / 20),
                bands = s.bands.filter { it.enabled && abs(it.gain) > 0.01 }.take(DspAudioProcessor.MAX_BANDS).map { DspBand(it.freq, it.gain, it.q, it.kind) },
            )
        }
    }
}

class AudioEffects private constructor(context: Context) {
    val engine: Dsp = dspEngine(context.filesDir.absolutePath)
    val presets = engine.presets()
    val targets = engine.targets()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _settings = MutableStateFlow(engine.settings())
    val settings: StateFlow<DspSettings> = _settings
    private val _profiles = MutableStateFlow(engine.profiles())
    val profiles: StateFlow<List<EqProfile>> = _profiles
    private val _curves = MutableStateFlow(engine.autoeqCurves(POINTS))
    val curves: StateFlow<AutoEqCurves> = _curves
    private var commitJob: Job? = null

    @Volatile var params = DspParams.from(_settings.value)
        private set

    @Volatile var version = 0
        private set

    fun edit(change: (DspSettings) -> DspSettings) {
        var s = change(_settings.value)
        if (s.autoPreamp) s = s.copy(preamp = engine.peakPreamp(s.bands))
        _settings.value = s
        publish()
        commitJob?.cancel()
        commitJob = scope.launch {
            delay(300)
            commitJob = null
            apply(engine.update(_settings.value))
        }
    }

    fun flush() {
        val job = commitJob ?: return
        job.cancel()
        commitJob = null
        apply(engine.update(_settings.value))
    }

    fun perform(op: (Dsp) -> DspSettings) {
        flush()
        apply(op(engine))
    }

    fun apply(s: DspSettings) {
        _settings.value = s
        _curves.value = engine.autoeqCurves(POINTS)
        publish()
    }

    fun setProfiles(p: List<EqProfile>) {
        _profiles.value = p
    }

    private fun publish() {
        params = DspParams.from(_settings.value)
        version++
    }

    companion object {
        const val POINTS = 160u

        @Volatile private var instance: AudioEffects? = null

        fun get(context: Context): AudioEffects = instance ?: synchronized(this) {
            instance ?: AudioEffects(context.applicationContext).also { instance = it }
        }
    }
}

class DspAudioProcessor(private val effects: AudioEffects) : BaseAudioProcessor() {
    private var sampleRate = 44100.0
    private var channels = 2
    private var float = false
    private var version = -1
    private var p = DspParams()
    private var bandCount = 0
    private val coefs = DoubleArray(MAX_BANDS * 5)
    private val states = DoubleArray(MAX_BANDS * 4)
    private val lp = DoubleArray(5)
    private val lpState = DoubleArray(4)
    private val delayLine = DoubleArray(MAX_DELAY * 2)
    private var delaySamples = 1
    private var writeIndex = 0
    private var crossNorm = 1.0
    private var widthNorm = 1.0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        if (inputAudioFormat.channelCount < 1) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        sampleRate = inputAudioFormat.sampleRate.toDouble()
        channels = inputAudioFormat.channelCount
        float = enc == C.ENCODING_PCM_FLOAT
        version = -1
        return inputAudioFormat
    }

    override fun onFlush() {
        clearState()
        version = -1
    }

    override fun onReset() {
        clearState()
        version = -1
    }

    private fun clearState() {
        states.fill(0.0)
        lpState.fill(0.0)
        delayLine.fill(0.0)
    }

    private fun refresh() {
        if (effects.version == version) return
        version = effects.version
        p = effects.params
        val nyquist = sampleRate / 2 * 0.98
        val count = min(p.bands.size, MAX_BANDS)
        if (count > bandCount) states.fill(0.0, bandCount * 4, count * 4)
        bandCount = count
        for (i in 0 until count) {
            val b = p.bands[i]
            coefficients(min(b.freq, nyquist), b.gain, max(b.q, 0.05), b.kind, sampleRate, coefs, i * 5)
        }
        val w = 2 * PI * min(p.cutoff, nyquist) / sampleRate
        val alpha = sin(w) / (2 * 0.707)
        val cw = cos(w)
        val a0 = 1 + alpha
        lp[0] = (1 - cw) / 2 / a0
        lp[1] = (1 - cw) / a0
        lp[2] = (1 - cw) / 2 / a0
        lp[3] = -2 * cw / a0
        lp[4] = (1 - alpha) / a0
        delaySamples = (p.delayMs / 1000 * sampleRate).roundToInt().coerceIn(1, MAX_DELAY - 1)
        crossNorm = 1 / (p.directGain + p.crossGain)
        widthNorm = 1 / maxOf(1.0, p.mid, p.side)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        refresh()
        val params = p
        if (!params.active) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val bytes = if (float) 4 else 2
        val frameBytes = bytes * channels
        val frames = size / frameBytes
        val start = input.position()
        val pre = if (params.eq) params.preamp else 1.0
        val direct = params.directGain * crossNorm
        val cross = params.crossGain * crossNorm
        val mid = params.mid * widthNorm
        val side = params.side * widthNorm
        val nb = if (params.eq) bandCount else 0
        val stereo = channels >= 2
        for (f in 0 until frames) {
            val base = start + f * frameBytes
            var l = read(input, base)
            var r = if (stereo) read(input, base + bytes) else l
            if (params.mono) {
                val m = 0.5 * (l + r)
                l = m
                r = m
            }
            if (params.crossfeed && stereo) {
                val fl = lp[0] * l + lpState[0]
                lpState[0] = lp[1] * l - lp[3] * fl + lpState[1]
                lpState[1] = lp[2] * l - lp[4] * fl
                val fr = lp[0] * r + lpState[2]
                lpState[2] = lp[1] * r - lp[3] * fr + lpState[3]
                lpState[3] = lp[2] * r - lp[4] * fr
                val ri = (writeIndex + MAX_DELAY - delaySamples) % MAX_DELAY
                val dl = delayLine[ri * 2]
                val dr = delayLine[ri * 2 + 1]
                delayLine[writeIndex * 2] = fl
                delayLine[writeIndex * 2 + 1] = fr
                writeIndex = (writeIndex + 1) % MAX_DELAY
                val nl = direct * l + cross * dr
                r = direct * r + cross * dl
                l = nl
            }
            if (params.width && stereo) {
                val m = 0.5 * (l + r) * mid
                val s = 0.5 * (l - r) * side
                l = m + s
                r = m - s
            }
            l *= pre
            r *= pre
            for (b in 0 until nb) {
                val c = b * 5
                val z = b * 4
                val yl = coefs[c] * l + states[z]
                states[z] = coefs[c + 1] * l - coefs[c + 3] * yl + states[z + 1]
                states[z + 1] = coefs[c + 2] * l - coefs[c + 4] * yl
                l = yl
                if (stereo) {
                    val yr = coefs[c] * r + states[z + 2]
                    states[z + 2] = coefs[c + 1] * r - coefs[c + 3] * yr + states[z + 3]
                    states[z + 3] = coefs[c + 2] * r - coefs[c + 4] * yr
                    r = yr
                }
            }
            if (!l.isFinite() || !r.isFinite()) {
                clearState()
                l = 0.0
                r = 0.0
            }
            write(out, l)
            if (stereo) write(out, r)
            for (ch in 2 until channels) {
                if (float) out.putFloat(input.getFloat(base + ch * bytes)) else out.putShort(input.getShort(base + ch * bytes))
            }
        }
        input.position(start + size)
        out.flip()
    }

    private fun read(buf: ByteBuffer, index: Int): Double =
        if (float) buf.getFloat(index).toDouble() else buf.getShort(index) / 32768.0

    private fun write(buf: ByteBuffer, v: Double) {
        val c = v.coerceIn(-1.0, 1.0)
        if (float) buf.putFloat(c.toFloat()) else buf.putShort((c * 32767.0).roundToInt().toShort())
    }

    companion object {
        const val MAX_BANDS = 32
        private const val MAX_DELAY = 1024

        fun coefficients(freq: Double, gain: Double, q: Double, kind: FilterKind, sr: Double, out: DoubleArray, at: Int) {
            val a = 10.0.pow(gain / 40)
            val w = 2 * PI * freq / sr
            val s = sin(w) / (2 * q)
            val c = cos(w)
            val sq = 2 * sqrt(a) * s
            val b0: Double; val b1: Double; val b2: Double; val a0: Double; val a1: Double; val a2: Double
            when (kind) {
                FilterKind.PEAKING -> { b0 = 1 + s * a; b1 = -2 * c; b2 = 1 - s * a; a0 = 1 + s / a; a1 = -2 * c; a2 = 1 - s / a }
                FilterKind.LOWSHELF -> {
                    b0 = a * (a + 1 - (a - 1) * c + sq); b1 = 2 * a * (a - 1 - (a + 1) * c); b2 = a * (a + 1 - (a - 1) * c - sq)
                    a0 = a + 1 + (a - 1) * c + sq; a1 = -2 * (a - 1 + (a + 1) * c); a2 = a + 1 + (a - 1) * c - sq
                }
                FilterKind.HIGHSHELF -> {
                    b0 = a * (a + 1 + (a - 1) * c + sq); b1 = -2 * a * (a - 1 + (a + 1) * c); b2 = a * (a + 1 + (a - 1) * c - sq)
                    a0 = a + 1 - (a - 1) * c + sq; a1 = 2 * (a - 1 - (a + 1) * c); a2 = a + 1 - (a - 1) * c - sq
                }
            }
            out[at] = b0 / a0
            out[at + 1] = b1 / a0
            out[at + 2] = b2 / a0
            out[at + 3] = a1 / a0
            out[at + 4] = a2 / a0
        }
    }
}

class DspRenderersFactory(
    private val appContext: Context,
    private val wrap: (AudioSink) -> AudioSink = { it },
) : DefaultRenderersFactory(appContext) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
        HiResSink(
            wrap(
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(true)
                    .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(DspAudioProcessor(AudioEffects.get(appContext))))
                    .build(),
            ),
            DspAudioProcessor(AudioEffects.get(appContext)),
        ) { PlaybackSettings.get(appContext).state.value }
}
