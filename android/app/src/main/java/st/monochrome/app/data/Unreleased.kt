package st.monochrome.app.data

import st.monochrome.core.Unreleased
import st.monochrome.core.isUnreleasedTrack
import st.monochrome.core.unreleasedRef

typealias UnreleasedArtist = st.monochrome.core.UnreleasedArtist
typealias UnreleasedEra = st.monochrome.core.UnreleasedEra
typealias UnreleasedArtistPage = st.monochrome.core.UnreleasedArtistPage
typealias UnreleasedProject = st.monochrome.core.UnreleasedProject
typealias UnreleasedRef = st.monochrome.core.UnreleasedRef

class UnreleasedApi internal constructor(private val core: Unreleased) {
    suspend fun artists(): List<UnreleasedArtist> = core.artists()

    suspend fun find(name: String): UnreleasedArtist? = core.findArtist(name)

    suspend fun artist(sheetId: String): UnreleasedArtistPage = core.artist(sheetId).let { p -> p.copy(eras = p.eras.distinctBy { it.name }) }

    suspend fun project(sheetId: String, era: String): UnreleasedProject =
        core.project(sheetId, era).let { p -> p.copy(tracks = p.tracks.distinctBy { it.id }, others = p.others.distinctBy { it.name }) }

    suspend fun search(sheetId: String, query: String): List<Track> = core.search(sheetId, query).distinctBy { it.id }

    suspend fun shuffle(sheetId: String): List<Track> = core.shuffle(sheetId)
}

val Track.isUnreleased: Boolean get() = isUnreleasedTrack(id)

fun unreleasedAlbum(id: String): UnreleasedRef? = unreleasedRef(id)

fun UnreleasedEra.albumId(sheetId: String): String = "$sheetId/$name"
