package st.monochrome.app.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ToInt16PcmAudioProcessor
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.ToFloatPcmAudioProcessor
import com.google.common.collect.ImmutableList
import java.nio.ByteBuffer

/**
 * DefaultAudioSink skips its audio processors for float output, so effects run here instead. Speed, pitch and AutoMix
 * only work on 16-bit audio, so the output drops to 16-bit while they are in use and goes back up on the next track.
 */
class HiResSink(
    private val sink: AudioSink,
    effects: AudioProcessor,
    private val config: () -> PlaybackConfig,
) : ForwardingAudioSink(sink) {
    private val toFloat = AudioProcessingPipeline(ImmutableList.of(ToFloatPcmAudioProcessor(), effects))
    private val toInt16 = AudioProcessingPipeline(ImmutableList.of(ToInt16PcmAudioProcessor()))
    private var pipeline: AudioProcessingPipeline? = null
    private var input: AudioSink.AudioSinkConfig? = null
    private var pending: ByteBuffer? = null
    private var params = PlaybackParameters.DEFAULT

    private val wanted: AudioProcessingPipeline
        get() = config().let { if (it.hiRes && !it.automix && params == PlaybackParameters.DEFAULT) toFloat else toInt16 }

    override fun getFormatSupport(format: Format): Int {
        val support = super.getFormatSupport(format)
        val direct = support == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY && Util.isEncodingHighResolutionPcm(format.pcmEncoding)
        return if (direct && !config().hiRes) AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING else support
    }

    override fun configure(config: AudioSink.AudioSinkConfig) {
        if (Util.isEncodingHighResolutionPcm(config.format.pcmEncoding)) return apply(config, wanted)
        sink.configure(config)
        input = null
        pipeline = null
    }

    private fun apply(config: AudioSink.AudioSinkConfig, next: AudioProcessingPipeline) {
        val output = try {
            next.configure(AudioProcessor.AudioFormat(config.format))
        } catch (e: AudioProcessor.UnhandledAudioFormatException) {
            throw AudioSink.ConfigurationException(e, config.format)
        }
        sink.configure(config.withFormat { setPcmEncoding(output.encoding) })
        next.flush(AudioProcessor.StreamMetadata.DEFAULT)
        input = config
        pipeline = next
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val config = input ?: return sink.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (pending == null) {
            if (!buffer.hasRemaining()) return true
            if (pipeline === toFloat && wanted !== toFloat) {
                apply(config.withFormat { setEncoderDelay(0) }, toInt16)
                sink.setPlaybackParameters(params)
            }
            pipeline!!.queueInput(buffer)
            pending = pipeline!!.output
        }
        if (!sink.handleBuffer(pending!!, presentationTimeUs, encodedAccessUnitCount)) return false
        pending = null
        return true
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        sink.setPlaybackParameters(playbackParameters)
        params = sink.playbackParameters
    }

    override fun getPlaybackParameters(): PlaybackParameters = params

    override fun flush() {
        pending = null
        pipeline?.flush(AudioProcessor.StreamMetadata.DEFAULT)
        sink.flush()
    }

    override fun reset() {
        pending = null
        input = null
        pipeline = null
        toFloat.reset()
        toInt16.reset()
        sink.reset()
    }

    private fun AudioSink.AudioSinkConfig.withFormat(change: Format.Builder.() -> Unit): AudioSink.AudioSinkConfig =
        AudioSink.AudioSinkConfig.Builder(format.buildUpon().apply(change).build())
            .setPreferredBufferSizeOverride(preferredBufferSizeOverride)
            .setOutputChannelMapping(outputChannelMapping)
            .setTimeline(timeline)
            .setMediaPeriodId(mediaPeriodId)
            .build()
}
