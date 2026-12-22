package st.monochrome.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import st.monochrome.app.R
import st.monochrome.app.i18n.UiText
import st.monochrome.core.AccountState
import st.monochrome.core.ChallengeHandler
import st.monochrome.core.ChallengeState
import st.monochrome.core.CoreConfig
import st.monochrome.core.CoreListener
import st.monochrome.core.CustomCoversState
import st.monochrome.core.DownloadProgress
import st.monochrome.core.DownloadSettings
import st.monochrome.core.DownloadState
import st.monochrome.core.HomeState
import st.monochrome.core.LegacyData
import st.monochrome.core.MonoCore
import st.monochrome.core.SecureStorage
import st.monochrome.core.SourceChoice
import st.monochrome.core.defaultApiRoot

internal class Gated<T>(initial: T) {
    private var revision: ULong? = null
    val flow = MutableStateFlow(initial)

    @Synchronized
    fun offer(value: T, rev: ULong) {
        if (revision.let { it != null && rev < it }) return
        revision = rev
        flow.value = value
    }
}

internal class CoreBridge : CoreListener, ChallengeHandler {
    val library = Gated(LibraryState(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), StreamQuality.LOSSLESS, true, emptyList(), emptyList()))
    val playlists = Gated(PlaylistsState(emptyList(), emptyList(), emptyList()))
    val user = MutableStateFlow<AccountUser?>(null)
    val profile = MutableStateFlow<Profile?>(null)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val authEvents = MutableSharedFlow<AuthEvent>(extraBufferCapacity = 8)
    val downloads = Gated(DownloadsState(emptyList(), DownloadSettings(null, false, null), 0, 0, 0, 0))
    val progress = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val sync = MutableStateFlow(SyncStatus(false, 0, null))
    val apiRoot = MutableStateFlow(defaultApiRoot())
    val challenge = MutableStateFlow(PlaybackSession.Challenge.None)
    val songs = MutableStateFlow(Shelf<Track>())
    val albums = MutableStateFlow(Shelf<Album>())
    val artists = MutableStateFlow(Shelf<Artist>())
    val genres = MutableStateFlow<List<Genre>>(emptyList())
    val explore = MutableStateFlow<Map<Int, ExploreFeed>>(emptyMap())
    val customCovers = MutableStateFlow(CustomCoversState(emptyMap(), emptyMap(), emptyMap()))
    val sourceMessages = MutableSharedFlow<UiText>(extraBufferCapacity = 4)
    val sources = MutableStateFlow(0)
    private var homeRevision = 0uL

    override fun onLibrary(state: LibraryState, revision: ULong) = library.offer(state, revision)

    override fun onPlaylists(state: PlaylistsState, revision: ULong) = playlists.offer(state, revision)

    override fun onAccount(state: AccountState) {
        user.value = state.user
        profile.value = state.profile
    }

    override fun onAccountMessage(message: String) {
        messages.tryEmit(message)
    }

    override fun onAuthEvent(event: AuthEvent) {
        authEvents.tryEmit(event)
    }

    override fun onDownloads(state: DownloadsState, revision: ULong) {
        downloads.offer(state, revision)
        val running = state.items.filter { it.state == DownloadState.DOWNLOADING }.mapTo(HashSet()) { it.track.id }
        progress.update { p -> p.filterKeys { it in running } }
    }

    override fun onDownloadProgress(progress: DownloadProgress) {
        this.progress.update { it + (progress.trackId to progress) }
    }

    override fun onSyncStatus(status: SyncStatus) {
        sync.value = status
    }

    override fun onApiRoot(root: String) {
        apiRoot.value = root
    }

    @Synchronized
    override fun onHome(state: HomeState) {
        if (state.revision < homeRevision) return
        homeRevision = state.revision
        songs.value = state.songs.let { Shelf(it.items, it.loading, it.failed, it.at) }
        albums.value = state.albums.let { Shelf(it.items, it.loading, it.failed, it.at) }
        artists.value = state.artists.let { Shelf(it.items, it.loading, it.failed, it.at) }
        genres.value = state.genres
        explore.value = state.explore.mapValues { (_, e) -> ExploreFeed(e) }
    }

    override fun onChallenge(state: ChallengeState) {
        challenge.value = when (state) {
            ChallengeState.IDLE -> PlaybackSession.Challenge.None
            ChallengeState.RUNNING -> PlaybackSession.Challenge.Running
            ChallengeState.INTERACTIVE -> PlaybackSession.Challenge.Interactive
            ChallengeState.FAILED -> PlaybackSession.Challenge.Failed
        }
    }

    override fun onCustomCovers(state: CustomCoversState) {
        CoverArt.update(state)
        customCovers.value = state
    }

    override fun onSourceUnavailable(title: String, source: SourceChoice) {
        sources.update { it + 1 }
        sourceMessages.tryEmit(UiText.Res(R.string.source_fell_back, UiText.Res(source.labelRes), title))
    }

    fun attach(core: MonoCore) {
        onCustomCovers(core.customCovers().state())
        core.library().let { library.offer(it.state(), it.revision()) }
        core.playlists().let { playlists.offer(it.state(), it.revision()) }
        onAccount(core.account().state())
        onSyncStatus(core.sync().status())
        onApiRoot(core.apiRoot())
        onHome(core.home().state())
        onChallenge(core.session().challenge())
        core.downloads().let { downloads.offer(it.state(), it.revision()) }
    }
}

private class VaultStorage(context: Context) : SecureStorage {
    private val vaults = mapOf("account" to SecureStore(context, "account.bin", "monochrome_account"))

    override fun read(key: String): String? = vaults[key]?.read()

    override fun write(key: String, value: String?) {
        vaults[key]?.write(value)
    }
}

internal fun createCore(context: Context, userAgent: String, bridge: CoreBridge): MonoCore {
    val core = MonoCore(CoreConfig(context.filesDir.absolutePath, userAgent), VaultStorage(context), bridge, bridge)
    if (core.needsLegacyImport()) {
        val api = context.getSharedPreferences("api", Context.MODE_PRIVATE)
        val session = context.getSharedPreferences("session", Context.MODE_PRIVATE)
        val probes = context.getSharedPreferences("stream_probes", Context.MODE_PRIVATE)
        core.importLegacy(
            LegacyData(
                apiRoot = api.getString("root", null),
                session = session.getString("session", null),
                sessionExpires = session.getLong("expires", 0),
                streamProbes = probes.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap(),
            ),
        )
    }
    bridge.attach(core)
    return core
}
