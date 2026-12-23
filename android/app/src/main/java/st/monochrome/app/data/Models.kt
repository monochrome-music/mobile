package st.monochrome.app.data

import st.monochrome.app.i18n.AppText
import st.monochrome.core.albumArtistLine
import st.monochrome.core.albumTypeLabel
import st.monochrome.core.albumYear
import st.monochrome.core.playlistShareUrl
import st.monochrome.core.probeDetails
import st.monochrome.core.probeLabel
import st.monochrome.core.qualityInfo
import st.monochrome.core.streamInfoLabel
import st.monochrome.core.trackArtistLine
import androidx.annotation.StringRes
import java.util.Locale
import st.monochrome.app.R

typealias ArtistRef = st.monochrome.core.ArtistRef
typealias Track = st.monochrome.core.Track
typealias Album = st.monochrome.core.Album
typealias Artist = st.monochrome.core.Artist
typealias AlbumPage = st.monochrome.core.AlbumPage
typealias ArtistPage = st.monochrome.core.ArtistPage
typealias TopResult = st.monochrome.core.TopResult
typealias SearchResults = st.monochrome.core.SearchResults
typealias StreamQuality = st.monochrome.core.StreamQuality
typealias LyricWord = st.monochrome.core.LyricWord
typealias LyricLine = st.monochrome.core.LyricLine
typealias Lyrics = st.monochrome.core.Lyrics
typealias SavedTrack = st.monochrome.core.SavedTrack
typealias SavedAlbum = st.monochrome.core.SavedAlbum
typealias SavedArtist = st.monochrome.core.SavedArtist
typealias ItemRef = st.monochrome.core.ItemRef
typealias LibraryState = st.monochrome.core.LibraryState
typealias UserPlaylist = st.monochrome.core.UserPlaylist
typealias UserFolder = st.monochrome.core.UserFolder
typealias PlaylistsState = st.monochrome.core.PlaylistsState
typealias AccountUser = st.monochrome.core.AccountUser
typealias Profile = st.monochrome.core.Profile
typealias SyncStatus = st.monochrome.core.SyncStatus
typealias Genre = st.monochrome.core.Genre
typealias StreamInfo = st.monochrome.core.StreamInfo
typealias StreamProbe = st.monochrome.core.StreamProbe
typealias AuthEvent = st.monochrome.core.AuthEvent

val Track.artistLine: String
    get() = if (artists.all { it.name.isBlank() }) AppText.string(R.string.common_unknown_artist) else trackArtistLine(this)

val Album.artistLine: String get() = albumArtistLine(this)
val Album.year: String? get() = albumYear(this)
val Album.typeLabel: String get() = albumTypeLabel(this)
val Album.type: String? get() = releaseType
@get:StringRes val Album.typeLabelRes: Int
    get() = when (releaseType?.uppercase(Locale.ROOT)) {
        "SINGLE" -> R.string.album_type_single
        "EP" -> R.string.album_type_ep
        "COMPILATION" -> R.string.album_type_compilation
        else -> R.string.album_type_album
    }

val AlbumPage.totalDurationMs: Long get() = tracks.sumOf { it.durationMs }

val SearchResults.isEmpty: Boolean get() = top == null && tracks.isEmpty() && albums.isEmpty() && artists.isEmpty()

val Lyrics.wordSynced: Boolean get() = synced?.any { it.words.isNotEmpty() } == true

val StreamQuality.param: String get() = qualityInfo(this).param
val StreamQuality.label: String get() = qualityInfo(this).label
val StreamQuality.detail: String get() = qualityInfo(this).detail
@get:StringRes val StreamQuality.labelRes: Int
    get() = when (this) {
        StreamQuality.LOSSLESS -> R.string.quality_lossless
        StreamQuality.HIGH -> R.string.quality_high
        StreamQuality.LOW -> R.string.quality_low
    }
@get:StringRes val StreamQuality.detailRes: Int
    get() = when (this) {
        StreamQuality.LOSSLESS -> R.string.quality_lossless_detail
        StreamQuality.HIGH -> R.string.quality_high_detail
        StreamQuality.LOW -> R.string.quality_low_detail
    }

val StreamProbe.label: String get() = probeLabel(this)
fun StreamProbe.details(excluded: Int): List<Pair<String, String>> = probeDetails(this, excluded).map { it.name to it.value }

val StreamInfo.label: String get() = streamInfoLabel(this)

internal class IdentityCache<K : Any, V>(private val compute: (K) -> V) {
    @Volatile private var last: Pair<K, V>? = null

    operator fun invoke(key: K): V = last?.takeIf { it.first === key }?.second ?: compute(key).also { last = key to it }
}

private val likedCache = IdentityCache<List<SavedTrack>, Set<String>> { l -> l.mapTo(HashSet()) { it.track.id } }
private val albumCache = IdentityCache<List<SavedAlbum>, Set<String>> { l -> l.mapTo(HashSet()) { it.album.id } }
private val artistCache = IdentityCache<List<SavedArtist>, Set<String>> { l -> l.mapTo(HashSet()) { it.artist.id } }

val LibraryState.likedIds: Set<String> get() = likedCache(liked)
val LibraryState.albumIds: Set<String> get() = albumCache(albums)
val LibraryState.artistIds: Set<String> get() = artistCache(artists)

fun LibraryState.isSaved(kind: String, id: String): Boolean = saved.any { it.kind == kind && it.id == id }

val UserPlaylist.trackList: List<Track> get() = tracks.map { it.track }
val UserPlaylist.images: List<String>
    get() = if (!cover.isNullOrBlank()) emptyList()
    else tracks.asSequence().mapNotNull { it.track.artwork }.distinct().take(4).toList()
val UserPlaylist.durationMs: Long get() = tracks.sumOf { it.track.durationMs }
val UserPlaylist.shareUrl: String get() = playlistShareUrl(id)

fun PlaylistsState.byId(id: String): UserPlaylist? = playlists.firstOrNull { it.id == id }
fun PlaylistsState.folder(id: String): UserFolder? = folders.firstOrNull { it.id == id }
fun PlaylistsState.folderOf(playlistId: String): UserFolder? = folders.firstOrNull { playlistId in it.playlists }
val UserFolder.isAlbums: Boolean get() = kind == "album"
val PlaylistsState.playlistFolders: List<UserFolder> get() = folders.filterNot { it.isAlbums }
val PlaylistsState.albumFolders: List<UserFolder> get() = folders.filter { it.isAlbums }
val PlaylistsState.inFolders: Set<String> get() = folders.flatMapTo(HashSet()) { it.playlists }
