package st.monochrome.app.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import st.monochrome.app.MainActivity
import st.monochrome.app.MonoApp
import st.monochrome.app.R
import st.monochrome.app.data.DownloadsState
import st.monochrome.app.i18n.localized
import st.monochrome.core.DownloadProgress
import st.monochrome.core.DownloadState

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    @OptIn(FlowPreview::class)
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as MonoApp).container
        val downloads = container.downloads
        val folder = container.downloadFolder
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, localized().getString(R.string.notification_channel_downloads), NotificationManager.IMPORTANCE_LOW))
        val first = build(downloads.state.value, emptyMap())
        try {
            ServiceCompat.startForeground(this, ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            scope.launch {
                combine(downloads.state, downloads.progress, folder.converting, ::Triple).debounce(400).collect { (state, progress, converting) ->
                    if (state.pending == 0 && !converting) {
                        ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        manager.notify(ID, build(state, progress))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun build(state: DownloadsState, progress: Map<String, DownloadProgress>): Notification {
        val total = state.pending + state.completed + state.failed
        val running = state.items.firstOrNull { it.state == DownloadState.DOWNLOADING }
        val p = running?.let { progress[it.track.id] }
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val res = localized().resources
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (state.pending == 0) res.getString(R.string.notification_converting) else res.getQuantityString(R.plurals.notification_downloading_songs, state.pending, state.pending))
            .setContentText(if (state.pending == 0) null else running?.track?.title ?: res.getString(R.string.notification_download_waiting))
            .setProgress(
                if (p != null && p.total > 0) 1000 else total.coerceAtLeast(1),
                if (p != null && p.total > 0) (p.bytes * 1000 / p.total).toInt() else state.completed,
                running == null,
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 7

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
        }
    }
}
