package st.monochrome.app.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.withContext
import st.monochrome.app.AppContainer
import st.monochrome.app.R
import st.monochrome.app.data.Track
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.images
import st.monochrome.app.data.offlineAlbum
import st.monochrome.app.i18n.localized

class AutoLibrary(private val context: Context, private val packageName: String, private val container: AppContainer, private val scope: CoroutineScope) : MediaLibrarySession.Callback {
    private val searches = HashMap<String, List<Track>>()
    private var recommended: List<Track>? = null

    private val sections = listOf(
        LIKED to R.string.auto_liked_songs,
        RECENT to R.string.auto_recently_played,
        PLAYLISTS to R.string.auto_playlists,
        ALBUMS to R.string.auto_saved_albums,
        DOWNLOADS to R.string.auto_downloads,
        RECOMMENDED to R.string.auto_recommended,
    )

    private val res get() = context.localized().resources

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
        LibraryResult.ofItem(folder(ROOT, context.getString(R.string.app_name)), params)
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
        val item = if (SEP in mediaId) {
            val (parent, id) = split(mediaId)
            tracks(parent).firstOrNull { it.id == id }?.let { browseItem(parent, it) }
        } else sections.firstOrNull { it.first == mediaId }?.let { folder(it.first, res.getString(it.second)) }
        item?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
    }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
        val items = runCatching { children(parentId) }.getOrDefault(emptyList())
        LibraryResult.ofItemList(paged(items, page, pageSize), params)
    }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = scope.future {
        val found = search(query)
        session.notifySearchResultChanged(browser, query, found.size, params)
        LibraryResult.ofVoid()
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
        val items = search(query).map { browseItem("$SEARCH$query", it) }
        LibraryResult.ofItemList(paged(items, page, pageSize), params)
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> = scope.future { resolve(mediaItems) }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
        if (controller.packageName != packageName) container.radio.set(null)
        val single = mediaItems.singleOrNull()
        if (single == null || SEP !in single.mediaId) {
            return@future MediaSession.MediaItemsWithStartPosition(resolve(mediaItems), startIndex, startPositionMs)
        }
        val (parent, id) = split(single.mediaId)
        val q = container.streaming.now
        val list = tracks(parent).filter { it.playable }
        val label = label(parent)
        MediaSession.MediaItemsWithStartPosition(
            list.map { it.toMediaItem(q, QueueSource.Context, label) },
            list.indexOfFirst { it.id == id }.coerceAtLeast(0),
            0,
        )
    }

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
        val saved = withContext(Dispatchers.IO) { ResumeQueue.load(context) } ?: throw UnsupportedOperationException()
        val current = saved.items[saved.index]
        val playable = saved.items.filter { it === current || container.offline.canPlay(it.track) }
        if (isForPlayback) {
            container.radio.set(null)
            mediaSession.player.shuffleModeEnabled = saved.shuffle
            mediaSession.player.repeatMode = saved.repeat
        }
        val q = container.streaming.now
        MediaSession.MediaItemsWithStartPosition(
            playable.map { it.track.toMediaItem(q, it.source, it.from) },
            playable.indexOfFirst { it === current },
            saved.positionMs,
        )
    }

    private suspend fun resolve(items: List<MediaItem>): MutableList<MediaItem> {
        val q = container.streaming.now
        return items.mapNotNull { item ->
            if (SEP !in item.mediaId && item.localConfiguration != null) return@mapNotNull item
            val (parent, id) = split(item.mediaId)
            tracks(parent).firstOrNull { it.id == id && it.playable }?.toMediaItem(q, QueueSource.Queue)
        }.toMutableList()
    }

    private suspend fun children(parentId: String): List<MediaItem> = when (parentId) {
        ROOT -> res.let { r -> sections.map { folder(it.first, r.getString(it.second)) } }
        PLAYLISTS -> res.let { r ->
            container.playlists.state.value.playlists.map { p ->
                folder("$PLAYLIST${p.id}", p.name, p.cover ?: p.images.firstOrNull(), MediaMetadata.MEDIA_TYPE_PLAYLIST, r.getQuantityString(R.plurals.auto_playlist_songs, p.tracks.size, p.tracks.size))
            }
        }
        ALBUMS -> container.library.state.value.albums.map { s ->
            folder("$ALBUM${s.album.id}", s.album.title, s.album.artwork, MediaMetadata.MEDIA_TYPE_ALBUM, s.album.artistLine)
        }
        else -> tracks(parentId).map { browseItem(parentId, it) }
    }

    private suspend fun tracks(parent: String): List<Track> {
        val lib = container.library.state.value
        return when {
            parent == LIKED -> lib.liked.map { it.track }
            parent == RECENT -> lib.history.map { it.track }.distinctBy { it.id }.take(50)
            parent == DOWNLOADS -> container.downloads.state.value.items.filter { it.state == st.monochrome.core.DownloadState.COMPLETED }.map { it.track }
            parent == RECOMMENDED -> recommended ?: loadRecommended().also { recommended = it.ifEmpty { null } }
            parent.startsWith(PLAYLIST) -> {
                val id = parent.removePrefix(PLAYLIST)
                container.playlists.refreshSmart(id)
                container.playlists.state.value.playlists.firstOrNull { it.id == id }?.tracks?.map { it.track }.orEmpty()
            }
            parent.startsWith(ALBUM) -> {
                val id = parent.removePrefix(ALBUM)
                runCatching { container.catalog.album(id).tracks }.getOrNull()
                    ?: container.downloads.state.value.offlineAlbum(id)?.tracks.orEmpty()
            }
            parent.startsWith(SEARCH) -> search(parent.removePrefix(SEARCH))
            else -> emptyList()
        }
    }

    private suspend fun loadRecommended(): List<Track> {
        val lib = container.library.state.value
        val seeds = (lib.history.map { it.track } + lib.liked.map { it.track }).distinctBy { it.id }.take(5)
        if (seeds.isEmpty()) return emptyList()
        val exclude = (lib.history.take(40) + lib.liked).mapTo(HashSet()) { it.track.id }
        return runCatching { container.recommendations.similarTo(seeds, exclude, 25) }.getOrDefault(emptyList())
    }

    private suspend fun search(query: String): List<Track> = searches[query]
        ?: runCatching { container.catalog.search(query).tracks }.getOrDefault(emptyList()).also { if (it.isNotEmpty()) searches[query] = it }

    private fun label(parent: String): String? = sections.firstOrNull { it.first == parent }?.second?.let { res.getString(it) }
        ?: when {
            parent.startsWith(PLAYLIST) -> container.playlists.state.value.playlists.firstOrNull { it.id == parent.removePrefix(PLAYLIST) }?.name
            parent.startsWith(ALBUM) -> container.library.state.value.albums.firstOrNull { it.album.id == parent.removePrefix(ALBUM) }?.album?.title
            else -> null
        }

    private fun folder(id: String, title: String, artwork: String? = null, type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, subtitle: String? = null): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(artwork?.let(Uri::parse))
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(type)
                    .build(),
            )
            .build()

    private fun browseItem(parent: String, track: Track): MediaItem =
        MediaItem.Builder()
            .setMediaId("$parent$SEP${track.id}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artistLine)
                    .setAlbumTitle(track.albumTitle)
                    .setArtworkUri(track.artwork?.let(Uri::parse))
                    .setDurationMs(track.durationMs.takeIf { it > 0 })
                    .setIsBrowsable(false)
                    .setIsPlayable(track.playable)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build(),
            )
            .build()

    private fun split(mediaId: String): Pair<String, String> = mediaId.substringBeforeLast(SEP) to mediaId.substringAfterLast(SEP)

    private fun <T> paged(items: List<T>, page: Int, pageSize: Int): List<T> =
        if (pageSize <= 0 || pageSize == Int.MAX_VALUE) items else items.drop(page * pageSize).take(pageSize)

    private companion object {
        const val SEP = "|"
        const val ROOT = "root"
        const val LIKED = "liked"
        const val RECENT = "recent"
        const val PLAYLISTS = "playlists"
        const val ALBUMS = "albums"
        const val DOWNLOADS = "downloads"
        const val RECOMMENDED = "recommended"
        const val PLAYLIST = "playlist:"
        const val ALBUM = "album:"
        const val SEARCH = "search:"
    }
}
