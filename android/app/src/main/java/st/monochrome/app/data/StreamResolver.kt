package st.monochrome.app.data

import androidx.annotation.StringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import st.monochrome.app.R
import st.monochrome.app.i18n.UiText
import st.monochrome.core.CoreException
import st.monochrome.core.SourceChoice
import st.monochrome.core.SourceOption
import st.monochrome.core.Streams
import java.io.IOException

class SessionRequiredException : IOException("Playback check required")

@get:StringRes val SourceChoice.labelRes: Int
    get() = when (this) {
        SourceChoice.AUTOMATIC -> R.string.source_automatic
        SourceChoice.SOURCE1 -> R.string.source_1
        SourceChoice.SOURCE2 -> R.string.source_2
        SourceChoice.SOURCE3 -> R.string.source_3
    }

class StreamResolver internal constructor(private val core: Streams, private val changes: MutableStateFlow<Int>, val messages: SharedFlow<UiText>) {
    val sources: StateFlow<Int> = changes

    fun canChoose(trackId: String): Boolean = core.canChooseSource(trackId)

    fun choice(trackId: String): SourceChoice = core.sourceChoice(trackId)

    fun options(trackId: String, quality: String): List<SourceOption> = core.sourceOptions(trackId, quality)

    fun choose(track: Track, choice: SourceChoice) {
        core.setSourceChoice(track.id, track.title, choice)
        changes.update { it + 1 }
    }

    fun clear() = core.clearCache()

    fun probed(info: StreamInfo): StreamProbe? = core.probed(info)

    fun saved(trackId: String, quality: String): StreamProbe? = core.saved(trackId, quality)

    fun save(trackId: String, quality: String, p: StreamProbe) = core.save(trackId, quality, p)

    fun probe(info: StreamInfo): StreamProbe? = runBlocking { core.probe(info) }

    fun info(trackId: String): StreamInfo? = core.info(trackId)

    fun info(trackId: String, quality: String): StreamInfo? = core.infoFor(trackId, quality)

    fun resolve(trackId: String, quality: String): StreamInfo = runBlocking {
        try {
            core.resolve(trackId, quality)
        } catch (e: CoreException.SessionRequired) {
            throw SessionRequiredException()
        } catch (e: CoreException) {
            throw IOException(e.message, e)
        }
    }

    fun forget(trackId: String) = core.forget(trackId)

    fun report(trackId: String, ok: Boolean) = core.report(trackId, ok)
}
