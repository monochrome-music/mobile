package st.monochrome.app.data

import android.content.res.Resources
import st.monochrome.app.R
import st.monochrome.core.ImportProgressListener
import st.monochrome.core.MonoCore
import st.monochrome.core.detectImportFormat
import st.monochrome.core.exportFileName
import st.monochrome.core.filterTracks
import st.monochrome.core.linkServiceName
import st.monochrome.core.missingTracksCsv
import st.monochrome.core.missingTracksFileName
import st.monochrome.core.parsePlaylist
import st.monochrome.core.playlistTrackOrder

typealias ImportFormat = st.monochrome.core.ImportFormat
typealias ImportEntry = st.monochrome.core.ImportEntry
typealias ParsedPlaylist = st.monochrome.core.ParsedPlaylist
typealias ImportedPlaylist = st.monochrome.core.ImportedPlaylist
typealias ImportResult = st.monochrome.core.ImportResult
typealias PlaylistLink = st.monochrome.core.PlaylistLink
typealias LinkImport = st.monochrome.core.LinkImport
typealias LinkCheck = st.monochrome.core.LinkCheck
typealias PlaylistSort = st.monochrome.core.PlaylistSort

class PlaylistIO internal constructor(private val core: MonoCore) {
    fun sort(id: String): PlaylistSort = core.playlistSort(id)

    fun setSort(id: String, sort: PlaylistSort) = core.setPlaylistSort(id, sort)

    suspend fun import(playlist: ParsedPlaylist, strictAlbum: Boolean, onProgress: (Int, Int, String, String) -> Unit): ImportResult =
        core.importPlaylist(playlist, strictAlbum, listener(onProgress))

    suspend fun importLink(url: String, onProgress: (Int, Int, String, String) -> Unit): LinkImport =
        core.importPlaylistLink(url, listener(onProgress))

    fun createLinked(name: String, description: String, isPublic: Boolean, list: LinkImport): UserPlaylist =
        core.createLinkedPlaylist(name, list.tracks, description, isPublic, list.link)

    suspend fun checkLink(id: String, manual: Boolean): LinkCheck = core.checkPlaylistLink(id, manual)

    fun stopLink(id: String) = core.stopPlaylistLink(id)

    private fun listener(onProgress: (Int, Int, String, String) -> Unit) = object : ImportProgressListener {
        override fun onProgress(current: UInt, total: UInt, title: String, artist: String) =
            onProgress(current.toInt(), total.toInt(), title, artist)
    }

    suspend fun export(playlist: UserPlaylist, json: Boolean): String =
        if (json) core.exportPlaylistJson(playlist) else core.exportPlaylistCsv(playlist)

    companion object {
        fun format(fileName: String): ImportFormat? = detectImportFormat(fileName)

        fun parse(format: ImportFormat, text: String): ParsedPlaylist = parsePlaylist(format, text)

        fun order(tracks: List<SavedTrack>, sort: PlaylistSort, query: String): List<Int> =
            playlistTrackOrder(tracks, sort, query).map { it.toInt() }

        fun filter(tracks: List<Track>, query: String): List<Int> = filterTracks(tracks, query).map { it.toInt() }

        fun missingText(res: Resources, name: String, entries: List<ImportEntry>): String =
            res.getString(R.string.playlist_import_missing_text_header, name) + "\n\n" +
                entries.joinToString("\n") { if (it.artist.isEmpty()) it.title else "${it.artist} - ${it.title}" }

        fun missingCsv(entries: List<ImportEntry>): String = missingTracksCsv(entries)

        fun missingFileName(name: String): String = missingTracksFileName(name)

        fun fileName(name: String, ext: String): String = exportFileName(name, ext)
    }
}

val PlaylistLink.serviceName: String get() = linkServiceName(service)

val ImportFormat.label: String get() = when (this) {
    ImportFormat.CSV -> "CSV"
    ImportFormat.JSPF -> "JSPF"
    ImportFormat.XSPF -> "XSPF"
    ImportFormat.XML -> "XML"
    ImportFormat.M3U -> "M3U"
}

val PlaylistSort.labelRes: Int get() = when (this) {
    PlaylistSort.CUSTOM -> R.string.playlist_sort_custom
    PlaylistSort.ADDED_NEWEST -> R.string.playlist_sort_added_newest
    PlaylistSort.ADDED_OLDEST -> R.string.playlist_sort_added_oldest
    PlaylistSort.TITLE -> R.string.playlist_sort_title
    PlaylistSort.ARTIST -> R.string.playlist_sort_artist
    PlaylistSort.ALBUM -> R.string.playlist_sort_album
}
