package st.monochrome.app.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import st.monochrome.app.MainActivity
import st.monochrome.app.MonoApp
import st.monochrome.app.data.RadioSession
import st.monochrome.app.data.SessionRequiredException

class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private var audio: PlaybackAudio? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sync: ConnectSync? = null
    private var partySync: PartySync? = null
    private var watch: QueueWatch? = null
    private var nextLoader: NextLoader? = null
    private var notice: AudioSessionNotice? = null
    private val retries = HashMap<String, Int>()
    private val reported = HashSet<String>()
    private var autoJob: Job? = null
    private var autoFailedFor: String? = null
    private var lastIndex = 0
    private var skips = 0

    override fun onCreate() {
        super.onCreate()
        val container = (application as MonoApp).container
        val resolver = container.resolver
        val keys = StreamKeys(resolver)

        val upstream = ResolvingDataSource.Factory(OkHttpDataSource.Factory(container.http)) { spec ->
            keys.resolve(spec)
        }
        val dataSource = CacheDataSource.Factory()
            .setCache(container.audioCache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheKeyFactory(keys::key)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        val settings = PlaybackSettings.get(this)
        val remote = RangedDataSource.Factory(dataSource) { settings.state.value.automix }
        val downloads = container.downloads
        val sources = DefaultMediaSourceFactory(LocalFirstDataSource.Factory(this, remote, container.downloadFolder::playable))
        lateinit var mixSink: MixSink
        player = ExoPlayer.Builder(this, DspRenderersFactory(this) { sink -> MixSink(sink).also { mixSink = it } })
            .setMediaSourceFactory(sources)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        mixSink.attach(player.playbackLooper)

        watch = QueueWatch(player, container, scope)
        nextLoader = NextLoader(this, player, container, dataSource, scope)
        player.addListener(ScrobbleListener(player, container.core.smart()))
        player.addListener(ResumeListener(this, scope))
        notice = AudioSessionNotice(this, player.audioSessionId).also(player::addListener)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val index = player.currentMediaItemIndex
                val back = index < lastIndex && reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
                lastIndex = index
                val blocked = mediaItem?.track?.let(container.menu::hides) == true
                if (blocked && skips < player.mediaItemCount) {
                    skips++
                    when {
                        back && player.hasPreviousMediaItem() -> player.seekToPreviousMediaItem()
                        player.hasNextMediaItem() -> player.seekToNextMediaItem()
                        else -> player.pause()
                    }
                    return
                }
                skips = 0
                mediaItem?.track?.let { container.library.recordPlay(it) }
                topUp()
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = topUp()

            override fun onRepeatModeChanged(repeatMode: Int) = topUp()

            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_READY) return
                val id = player.currentMediaItem?.mediaId ?: return
                retries.remove(id)
                if (downloads.localPath(id) == null && reported.add(id)) scope.launch(Dispatchers.IO) { resolver.report(id, true) }
            }

            override fun onPlayerError(error: PlaybackException) {
                val item = player.currentMediaItem ?: return
                val id = item.mediaId
                if (error.isSessionError()) {
                    resolver.forget(id)
                    container.session.invalidate()
                    scope.launch {
                        container.session.ensure()
                        if (container.session.isFresh()) {
                            player.prepare()
                            player.play()
                        }
                    }
                    return
                }
                val attempt = retries.getOrDefault(id, 0)
                if (error.cause !is SourceChangedException) resolver.report(id, false)
                if (attempt < 2) {
                    retries[id] = attempt + 1
                    val pos = player.currentPosition
                    player.prepare()
                    player.seekTo(pos)
                    player.play()
                } else if (player.hasNextMediaItem()) {
                    retries.remove(id)
                    item.track?.let { resolver.skipped(it.title) }
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
            }
        })

        val intent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        scope.launch {
            container.library.state.map { it.autoplay }.distinctUntilChanged().collect { on ->
                autoFailedFor = null
                if (on) topUp()
            }
        }
        scope.launch {
            container.streaming.current.collect { q ->
                for (i in 0 until player.mediaItemCount) {
                    if (i == player.currentMediaItemIndex) continue
                    val item = player.getMediaItemAt(i)
                    val updated = item.withQuality(q)
                    if (updated !== item) player.replaceMediaItem(i, updated)
                }
            }
        }
        audio = PlaybackAudio(this, player, sources, scope, mixSink, container.menu::hides, container.party.following, container.core.smart()::ended)
        scope.launch {
            container.radio.state.collect {
                autoJob?.cancel()
                autoFailedFor = null
                container.radio.setLoading(false)
                topUp()
            }
        }
        session = MediaLibrarySession.Builder(this, player, AutoLibrary(this, packageName, container, scope)).setSessionActivity(intent)
            .setBitmapLoader(CacheBitmapLoader(OfflineArtwork(DataSourceBitmapLoader(this), container::offlineArtwork))).build()
        sync = ConnectSync(player, container, scope).also { it.attach() }
        partySync = PartySync(player, container, scope, ::topUp).also { it.attach() }
    }

    private fun remaining(): Int {
        val tl = player.currentTimeline
        if (tl.isEmpty) return 0
        var n = 0
        var i = tl.getNextWindowIndex(player.currentMediaItemIndex, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        while (i != C.INDEX_UNSET && n < 5) {
            n++
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        }
        return n
    }

    private fun topUp() {
        val container = (application as MonoApp).container
        if (container.party.following.value) {
            autoJob?.cancel()
            return
        }
        if (container.offline.isOffline) return
        container.radio.state.value?.let { return radioTopUp(it) }
        if (!container.library.state.value.autoplay) return
        if (player.mediaItemCount == 0 || player.repeatMode != Player.REPEAT_MODE_OFF) return
        if (autoJob?.isActive == true || remaining() > 4) return
        val current = player.currentMediaItem?.track ?: return
        if (autoFailedFor == current.id) return
        val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
        val seeds = buildList {
            add(current)
            items.subList(0, player.currentMediaItemIndex).asReversed().mapNotNull { it.track }.take(4).forEach(::add)
        }
        val exclude = items.mapNotNullTo(HashSet()) { it.track?.id } +
            container.library.state.value.history.take(40).map { it.track.id }
        autoJob = scope.launch {
            val q = container.streaming.now
            val recs = runCatching {
                container.recommendations.similarTo(seeds, exclude, 10) { batch ->
                    withContext(Dispatchers.Main) {
                        if (container.library.state.value.autoplay && container.radio.state.value == null && player.mediaItemCount > 0)
                            player.addMediaItems(batch.map { it.toMediaItem(q, QueueSource.Auto, "Autoplay") })
                    }
                }
            }.getOrDefault(emptyList())
            if (recs.isEmpty()) autoFailedFor = current.id
        }
    }

    private fun radioTopUp(radio: RadioSession) {
        val container = (application as MonoApp).container
        if (player.mediaItemCount == 0 || autoJob?.isActive == true || remaining() > 2) return
        if (autoFailedFor == radio.name + player.mediaItemCount) return
        val ids = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).track?.id }
        container.radio.setLoading(true)
        autoJob = scope.launch {
            val q = container.streaming.now
            val batch = runCatching { container.radio.batch(radio.seeds, ids) }.getOrDefault(emptyList())
            if (container.radio.state.value != radio) return@launch
            container.radio.setLoading(false)
            if (batch.isEmpty()) autoFailedFor = radio.name + player.mediaItemCount
            else player.addMediaItems(batch.map { it.toMediaItem(q, QueueSource.Auto, radio.name) })
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (PlaybackSettings.get(this).state.value.stopOnSwipe) pauseAllPlayersAndStopSelf()
        else if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        sync?.detach()
        sync = null
        partySync?.detach()
        partySync = null
        watch?.release()
        nextLoader?.release()
        notice?.close()
        audio?.release()
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    private fun PlaybackException.isSessionError(): Boolean {
        var c: Throwable? = this
        while (c != null) {
            if (c is SessionRequiredException) return true
            if (c is HttpDataSource.InvalidResponseCodeException && c.responseCode == 401) return true
            c = c.cause
        }
        return false
    }
}
