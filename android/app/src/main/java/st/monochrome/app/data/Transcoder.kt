package st.monochrome.app.data

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import st.monochrome.core.DownloadFormat

val DownloadFormat.isOpus: Boolean
    get() = this == DownloadFormat.OPUS || this == DownloadFormat.OPUS192 || this == DownloadFormat.OPUS160

val DownloadFormat.kbps: Int
    get() = when (this) {
        DownloadFormat.OPUS192 -> 192
        DownloadFormat.OPUS160 -> 160
        else -> 256
    }

object Transcoder {

    val supported: List<DownloadFormat>
        get() = buildList {
            add(DownloadFormat.ORIGINAL)
            if (hasEncoder(MediaFormat.MIMETYPE_AUDIO_AAC)) add(DownloadFormat.AAC)
            if (Build.VERSION.SDK_INT >= 29 && hasEncoder(MediaFormat.MIMETYPE_AUDIO_OPUS)) {
                add(DownloadFormat.OPUS)
                add(DownloadFormat.OPUS192)
                add(DownloadFormat.OPUS160)
            }
        }

    private fun hasEncoder(mime: String): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .any { it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, ignoreCase = true) } }

    fun convert(src: File, dst: File, format: DownloadFormat): Boolean {
        val target = when (format) {
            DownloadFormat.AAC -> MediaFormat.MIMETYPE_AUDIO_AAC
            DownloadFormat.OPUS, DownloadFormat.OPUS192, DownloadFormat.OPUS160 -> if (Build.VERSION.SDK_INT >= 29) MediaFormat.MIMETYPE_AUDIO_OPUS else return false
            else -> return false
        }
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: Encoder? = null
        try {
            extractor.setDataSource(src.path)
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            extractor.selectTrack(index)
            val input = extractor.getTrackFormat(index)
            val dec = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME)!!)
            decoder = dec
            dec.configure(input, null, null, 0)
            dec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var pcmFloat = false
            var resampler: Resampler? = null
            while (true) {
                if (!inputDone) {
                    val i = dec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = dec.getInputBuffer(i)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = dec.outputFormat
                    val encoding = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) return false
                    pcmFloat = encoding == AudioFormat.ENCODING_PCM_FLOAT
                    if (encoder == null) {
                        val rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (channels !in 1..2) return false
                        val out = if (format.isOpus) 48_000 else min(rate, 48_000)
                        encoder = Encoder(target, out, channels, format.kbps, dst)
                        resampler = Resampler(rate, out, channels)
                    }
                } else if (o >= 0) {
                    val buf = dec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    val enc = encoder
                    val rs = resampler
                    if (info.size > 0 && enc != null && rs != null) {
                        val samples = if (pcmFloat) {
                            val fb = buf.asFloatBuffer()
                            FloatArray(fb.remaining()).also { fb.get(it) }
                        } else {
                            val sb = buf.asShortBuffer()
                            val s = ShortArray(sb.remaining()).also { sb.get(it) }
                            FloatArray(s.size) { s[it] / 32768f }
                        }
                        rs.push(samples) { enc.write(it) }
                    }
                    dec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            val enc = encoder ?: return false
            resampler?.finish { enc.write(it) }
            enc.finish()
            encoder = null
            val written = enc.durationUs
            val expected = if (input.containsKey(MediaFormat.KEY_DURATION)) input.getLong(MediaFormat.KEY_DURATION) else written
            return written > 0 && abs(expected - written) < SLACK_US && abs(durationUs(dst) - written) < SLACK_US
        } catch (_: Exception) {
            return false
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
            encoder?.abort()
        }
    }

    fun durationUs(file: File): Long {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            if (extractor.trackCount == 0) return 0
            extractor.selectTrack(0)
            var last = 0L
            while (extractor.sampleTime >= 0) {
                last = extractor.sampleTime
                extractor.advance()
            }
            return last
        } finally {
            extractor.release()
        }
    }

    private const val SLACK_US = 500_000L

    private class Encoder(mime: String, private val rate: Int, private val channels: Int, kbps: Int, dst: File) {
        private val codec = MediaCodec.createEncoderByType(mime)
        private val muxer = MediaMuxer(
            dst.path,
            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 else MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
        )
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        private var frames = 0L
        val durationUs: Long get() = frames * 1_000_000L / rate

        init {
            val f = MediaFormat.createAudioFormat(mime, rate, channels)
            f.setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        }

        fun write(pcm: ShortArray) {
            var off = 0
            while (off < pcm.size) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i < 0) {
                    drain(false)
                    continue
                }
                val buf = codec.getInputBuffer(i)!!.order(ByteOrder.nativeOrder())
                buf.clear()
                val n = min(pcm.size - off, buf.remaining() / 2 / channels * channels)
                buf.asShortBuffer().put(pcm, off, n)
                codec.queueInputBuffer(i, 0, n * 2, frames * 1_000_000L / rate, 0)
                frames += n / channels
                off += n
                drain(false)
            }
        }

        fun finish() {
            var queued = false
            while (!queued) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    codec.queueInputBuffer(i, 0, 0, frames * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    queued = true
                } else drain(false)
            }
            check(drain(true))
            codec.stop()
            muxer.stop()
            muxer.release()
            codec.release()
        }

        fun abort() {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { muxer.release() }
        }

        private fun drain(end: Boolean): Boolean {
            var idle = 0
            while (true) {
                val o = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                when {
                    o == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end || ++idle > 500) return false
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    }
                    o >= 0 -> {
                        val buf = codec.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return track >= 0
                    }
                }
            }
        }
    }

    private class Resampler(inRate: Int, outRate: Int, private val channels: Int) {
        private val same = inRate == outRate
        private val step = inRate.toDouble() / outRate
        private val table: Array<FloatArray>
        private var buf = FloatArray(0)
        private var frames = 0
        private var pos = TAPS.toDouble()

        init {
            val cutoff = min(1.0, outRate.toDouble() / inRate) * 0.94
            table = Array(PHASES + 1) { p ->
                val frac = p.toDouble() / PHASES
                val taps = DoubleArray(TAPS * 2) { k ->
                    val x = k - TAPS + 1 - frac
                    val s = if (x == 0.0) 1.0 else sin(PI * cutoff * x) / (PI * cutoff * x)
                    val w = 0.42 + 0.5 * cos(PI * x / TAPS) + 0.08 * cos(2 * PI * x / TAPS)
                    if (kotlin.math.abs(x) >= TAPS) 0.0 else s * w
                }
                val sum = taps.sum()
                FloatArray(taps.size) { (taps[it] / sum).toFloat() }
            }
            if (!same) append(FloatArray(TAPS * channels))
        }

        fun push(samples: FloatArray, out: (ShortArray) -> Unit) {
            if (same) {
                out(ShortArray(samples.size) { clamp(samples[it]) })
                return
            }
            append(samples)
            run(out)
        }

        fun finish(out: (ShortArray) -> Unit) {
            if (same) return
            append(FloatArray(TAPS * 2 * channels))
            run(out)
        }

        private fun append(samples: FloatArray) {
            val need = frames * channels + samples.size
            if (need > buf.size) buf = buf.copyOf(maxOf(need, buf.size * 2))
            System.arraycopy(samples, 0, buf, frames * channels, samples.size)
            frames += samples.size / channels
        }

        private fun run(out: (ShortArray) -> Unit) {
            val avail = ((frames - TAPS - pos) / step).toInt().coerceAtLeast(0)
            if (avail == 0) return
            val res = ShortArray(avail * channels)
            for (n in 0 until avail) {
                val base = floor(pos).toInt()
                val taps = table[((pos - base) * PHASES).roundToInt()]
                val start = base - TAPS + 1
                for (c in 0 until channels) {
                    var acc = 0f
                    var idx = start * channels + c
                    for (k in taps.indices) {
                        acc += buf[idx] * taps[k]
                        idx += channels
                    }
                    res[n * channels + c] = clamp(acc)
                }
                pos += step
            }
            out(res)
            val drop = (floor(pos).toInt() - TAPS).coerceAtLeast(0)
            if (drop > 0) {
                System.arraycopy(buf, drop * channels, buf, 0, (frames - drop) * channels)
                frames -= drop
                pos -= drop
            }
        }

        private fun clamp(v: Float): Short = (v * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()

        companion object {
            const val TAPS = 16
            const val PHASES = 256
        }
    }
}
