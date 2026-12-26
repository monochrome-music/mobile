package st.monochrome.app.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import st.monochrome.app.AppContainer
import st.monochrome.app.data.isPodcast

class NextLoader(
    context: Context,
    private val player: ExoPlayer,
    private val container: AppContainer,
    private val cache: CacheDataSource.Factory,
    private val scope: CoroutineScope,
) : Player.Listener, AnalyticsListener {
    private val settings = PlaybackSettings.get(context)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val window = Timeline.Window()
    private var writer: CacheWriter? = null
    private var job: Job? = null
    private var loading: String? = null
    private var finished: String? = null
    private var opened: String? = null
    private var waitUntil = 0L
    private var ticker: Job? = null

    init {
        player.addListener(this)
        player.addAnalyticsListener(this)
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (!events.containsAny(
                Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
            )
        ) return
        check()
        if (!player.playWhenReady) {
            ticker?.cancel()
            ticker = null
        } else if (ticker == null) {
            ticker = scope.launch {
                while (true) {
                    delay(2_000)
                    check()
                }
            }
        }
    }

    override fun onLoadStarted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) {
        if (eventTime.windowIndex >= eventTime.timeline.windowCount) return
        opened = eventTime.timeline.getWindow(eventTime.windowIndex, window).mediaItem.address
        if (opened == loading) stop()
    }

    fun release() {
        ticker?.cancel()
        stop()
        player.removeListener(this)
        player.removeAnalyticsListener(this)
    }

    private fun check() {
        val next = next()
        val address = next?.address
        if (loading != null && (address != loading || !buffered(KEEP_MS))) stop()
        if (address == null || loading != null || address == finished || address == opened) return
        if (SystemClock.elapsedRealtime() < waitUntil || !buffered(START_MS) || !reached()) return
        start(next, address)
    }

    private fun start(item: MediaItem, address: String) {
        val uri = item.localConfiguration?.uri ?: return
        val w = CacheWriter(cache.createDataSource(), DataSpec(uri), null, null)
        writer = w
        loading = address
        job = scope.launch {
            val ok = try {
                runInterruptible(Dispatchers.IO) { w.cache() }
                true
            } catch (_: IOException) {
                false
            }
            ensureActive()
            writer = null
            loading = null
            if (ok) finished = address else waitUntil = SystemClock.elapsedRealtime() + RETRY_MS
        }
    }

    private fun stop() {
        if (loading == null) return
        writer?.cancel()
        job?.cancel()
        writer = null
        job = null
        loading = null
        waitUntil = SystemClock.elapsedRealtime() + 1_000
    }

    private fun next(): MediaItem? {
        if (!player.playWhenReady || player.playbackState != Player.STATE_READY || container.offline.isOffline || !allowed()) return null
        val timeline = player.currentTimeline
        val current = player.currentMediaItemIndex
        var i = timeline.getNextWindowIndex(current, player.repeatMode, player.shuffleModeEnabled)
        repeat(5) {
            if (i == C.INDEX_UNSET || i == current) return null
            val item = timeline.getWindow(i, window).mediaItem
            val track = item.track ?: return null
            if (!container.menu.hides(track)) {
                val uri = item.localConfiguration?.uri
                val saved = container.downloadFolder.playable(item.mediaId) != null
                return item.takeIf { uri?.scheme == SCHEME && !track.isPodcast && !saved }
            }
            i = timeline.getNextWindowIndex(i, player.repeatMode, player.shuffleModeEnabled)
        }
        return null
    }

    private fun buffered(ms: Long): Boolean {
        val end = player.duration
        return player.bufferedPosition - player.currentPosition >= ms || end != C.TIME_UNSET && player.bufferedPosition >= end - 500
    }

    private fun reached(): Boolean {
        if (settings.state.value.preload != PreloadMode.Half) return true
        val end = player.duration
        return end != C.TIME_UNSET && player.currentPosition >= end / 2
    }

    private fun allowed(): Boolean {
        if (settings.state.value.preload == PreloadMode.Off) return false
        if (settings.state.value.preloadMobile) return true
        val caps = connectivity?.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        val cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        return !cellular && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private val MediaItem.address: String? get() = localConfiguration?.uri?.toString()

    private companion object {
        const val START_MS = 30_000L
        const val KEEP_MS = 10_000L
        const val RETRY_MS = 30_000L
    }
}
