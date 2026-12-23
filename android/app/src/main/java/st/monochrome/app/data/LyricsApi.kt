package st.monochrome.app.data

import st.monochrome.core.LyricsExport
import st.monochrome.core.LyricsFormat
import st.monochrome.core.LyricsProvider
import st.monochrome.core.LyricsSource
import st.monochrome.core.LyricsApi as CoreLyrics

class LyricsApi internal constructor(private val core: CoreLyrics) {
    fun peek(track: Track): Lyrics? = core.peek(track)

    suspend fun get(track: Track): Lyrics = core.get(track)

    suspend fun translate(track: Track): Lyrics = core.translate(track)

    suspend fun romanize(track: Track): Lyrics = core.romanize(track)

    fun offset(trackId: String): Long = core.offset(trackId)

    fun setOffset(trackId: String, ms: Long) = core.setOffset(trackId, ms)

    fun export(track: Track, format: LyricsFormat): LyricsExport? = core.export(track, format)

    suspend fun sources(track: Track): List<LyricsSource> = core.sources(track)

    fun useSource(trackId: String, index: UInt): Lyrics? = core.useSource(trackId, index)

    fun providers(): List<LyricsProvider> = core.providers()

    fun setProviders(providers: List<LyricsProvider>) = core.setProviders(providers)
}
