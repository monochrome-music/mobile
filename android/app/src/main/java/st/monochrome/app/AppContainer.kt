package st.monochrome.app

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.Cache
import okhttp3.OkHttpClient
import st.monochrome.app.data.Account
import st.monochrome.app.data.CatalogApi
import st.monochrome.app.data.CloudSync
import st.monochrome.app.data.CoreBridge
import st.monochrome.app.data.Covers
import st.monochrome.app.data.DownloadFolder
import st.monochrome.app.data.Downloads
import st.monochrome.app.data.Exporter
import st.monochrome.app.data.HomeFeed
import st.monochrome.app.data.HomePrefs
import st.monochrome.app.data.Library
import st.monochrome.app.data.LyricsApi
import st.monochrome.app.data.Menu
import st.monochrome.app.data.Pages
import st.monochrome.app.data.Offline
import st.monochrome.app.data.PlaybackSession
import st.monochrome.app.data.PlaylistIO
import st.monochrome.app.data.Playlists
import st.monochrome.app.data.PodcastsApi
import st.monochrome.app.data.UnreleasedApi
import st.monochrome.app.data.Radio
import st.monochrome.app.data.Profiles
import st.monochrome.app.data.Recommendations
import st.monochrome.app.data.StreamResolver
import st.monochrome.app.data.StreamingQuality
import st.monochrome.app.data.Updater
import st.monochrome.app.data.createCore
import st.monochrome.app.playback.DeviceConnect
import st.monochrome.app.playback.DownloadService

class AppContainer(private val context: Context) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .cache(Cache(File(context.cacheDir, "http"), 64L * 1024 * 1024))
        .addInterceptor { chain ->
            val req = chain.request()
            chain.proceed(if (req.header("User-Agent") == null) req.newBuilder().header("User-Agent", USER_AGENT).build() else req)
        }
        .build()

    private val bridge = CoreBridge()
    val core = createCore(context, USER_AGENT, bridge)

    val apiRoot: StateFlow<String> = bridge.apiRoot
    private val saved = core.downloads()
    val catalog = CatalogApi(core.catalog())
    val podcasts = PodcastsApi(core.podcasts())
    val unreleased = UnreleasedApi(core.unreleased())
    val session = PlaybackSession(core.session(), bridge.challenge)
    val resolver = StreamResolver(core.streams(), bridge.sources, bridge.sourceMessages)
    val lyrics = LyricsApi(core.lyrics())
    val library = Library(core.library(), bridge.library.flow)
    val streaming = StreamingQuality(context, library)
    val recommendations = Recommendations(core.recommendations())
    val radio = Radio(core)
    val account = Account(core.account(), bridge.user, bridge.profile, bridge.messages, bridge.authEvents)
    val profiles = Profiles(core.account(), core)
    val playlists = Playlists(core.playlists(), core.smart(), bridge.playlists.flow)
    val shared = core.shared()
    val sync = CloudSync(core.sync(), bridge.sync)
    val home = HomeFeed(core.home(), bridge)
    val downloads = Downloads(context, core.downloads(), bridge.downloads.flow, bridge.progress)

    fun offlineArtwork(url: String): File? = saved.artworkPath(url)?.let(::File)

    val covers = Covers(context, core.customCovers(), bridge.customCovers)
    val menu = Menu(core)
    val pages = Pages(core)
    val homePrefs = HomePrefs(context)
    val playlistIO = PlaylistIO(core)
    val offline = Offline(context, downloads)
    val exporter = Exporter(context, core)
    val downloadFolder = DownloadFolder(context, core, downloads)
    val connect = DeviceConnect(context, core.connect(), core.cast()) { streaming.now.name.lowercase() }
    val updater = Updater(context, http)

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    init {
        scope.launch {
            downloads.state.map { it.pending > 0 }.distinctUntilChanged().collect { if (it) DownloadService.start(context) }
        }
    }
    val openPlaylist = MutableStateFlow<String?>(null)

    val audioCache: SimpleCache by lazy {
        SimpleCache(
            File(context.cacheDir, "audio"),
            LeastRecentlyUsedCacheEvictor(768L * 1024 * 1024),
            StandaloneDatabaseProvider(context),
        )
    }

    companion object {
        const val USER_AGENT = "Monochrome-Android/${BuildConfig.VERSION_NAME}"
    }

    fun setApiRoot(root: String?) = core.setApiRoot(root)
}
