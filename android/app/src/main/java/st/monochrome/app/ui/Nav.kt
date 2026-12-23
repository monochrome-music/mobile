package st.monochrome.app.ui

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.serialization.Serializable
import st.monochrome.app.AppContainer
import st.monochrome.app.data.Album
import st.monochrome.app.data.Artist
import st.monochrome.app.data.Track
import st.monochrome.app.i18n.UiText
import st.monochrome.app.i18n.coreText
import st.monochrome.app.playback.PlayerConnection

@Serializable object HomeRoute
@Serializable data class SearchRoute(val query: String? = null)
@Serializable object LibraryRoute
@Serializable data class AlbumRoute(val id: String)
@Serializable data class ArtistRoute(val id: String)
@Serializable data class CollectionRoute(val kind: String)
@Serializable object SettingsRoute
@Serializable object DataRoute
@Serializable object LoginRoute
@Serializable object AccountRoute
@Serializable data class PlaylistRoute(val id: String)
@Serializable object PlaybackSettingsRoute
@Serializable data class TrackRoute(val id: String)
@Serializable object BlockedRoute
@Serializable data class MixRoute(val id: String)
@Serializable data class GenreRoute(val id: Int, val name: String)
@Serializable object HomeSettingsRoute
@Serializable data class ProfileRoute(val username: String)
@Serializable object AppearanceRoute
@Serializable object PodcastsRoute
@Serializable data class PodcastShowRoute(val id: String)
@Serializable object UnreleasedRoute
@Serializable data class UnreleasedArtistRoute(val sheetId: String)
@Serializable data class UnreleasedProjectRoute(val sheetId: String, val era: String)

class MonoActions(
    val resources: Resources,
    val container: AppContainer,
    val player: PlayerConnection,
    val openAlbum: (String) -> Unit,
    val openArtist: (String) -> Unit,
    val openCollection: (String) -> Unit,
    val openSearch: (String?) -> Unit,
    val openSettings: () -> Unit,
    val back: () -> Unit,
    val showTrackMenu: (Track) -> Unit,
    val toast: (String) -> Unit,
    val openPlaylist: (String) -> Unit = {},
    val openLogin: () -> Unit = {},
    val openAccount: () -> Unit = {},
    val openProfile: (String) -> Unit = {},
    val openAppearance: () -> Unit = {},
    val addToPlaylist: (List<Track>) -> Unit = {},
    val download: (List<Track>) -> Unit = {},
    val openPlaybackSettings: () -> Unit = {},
    val openTrack: (String) -> Unit = {},
    val openBlocked: () -> Unit = {},
    val openMix: (String) -> Unit = {},
    val navigate: (Any) -> Unit = {},
    val openData: () -> Unit = {},
) {
    val library get() = container.library
    val playlists get() = container.playlists
    val downloads get() = container.downloads

    fun str(@StringRes id: Int, vararg args: Any): String = resources.getString(id, *args)
    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String = resources.getQuantityString(id, count, *args)
    fun text(t: UiText): String = t.resolve(resources)
    fun core(text: String): String = coreText(text).resolve(resources)

    fun open(album: Album) = openAlbum(album.id)
    fun open(artist: Artist) = openArtist(artist.id)

    fun openArtistOf(track: Track) {
        track.artists.firstOrNull { it.id.isNotEmpty() }?.let { openArtist(it.id) }
    }

    fun openAlbumOf(track: Track) {
        track.albumId?.let(openAlbum)
    }
}

val LocalMono = staticCompositionLocalOf<MonoActions> { error("MonoActions not provided") }
