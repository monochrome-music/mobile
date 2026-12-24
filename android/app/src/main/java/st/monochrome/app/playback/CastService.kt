package st.monochrome.app.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import st.monochrome.app.AppContainer
import st.monochrome.app.MainActivity
import st.monochrome.app.MonoApp
import st.monochrome.app.R
import st.monochrome.app.data.artistLine
import st.monochrome.app.i18n.localized
import st.monochrome.core.CastStatus
import androidx.media3.session.R as MediaR

class CastService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: CastPlayer? = null
    private var session: MediaSession? = null
    private var controller: ListenableFuture<MediaController>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as MonoApp).container
        val connect = container.connect
        val fresh = session == null
        if (fresh) open(container)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, localized().getString(R.string.notification_channel_casting), NotificationManager.IMPORTANCE_LOW))
        try {
            ServiceCompat.startForeground(this, ID, build(connect.casting.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            STOP -> connect.stopCast()
            null -> Unit
            else -> connect.command(intent.action!!)
        }
        if (fresh) {
            scope.launch { connect.casting.collect { player?.update() } }
            scope.launch {
                connect.casting.map { s -> s?.let { Shown(it.device.name, it.playback.track?.id, it.playback.playing) } }.distinctUntilChanged().collect { shown ->
                    if (shown == null) {
                        ServiceCompat.stopForeground(this@CastService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        manager.notify(ID, build(connect.casting.value))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun open(container: AppContainer) {
        val p = CastPlayer(container.connect) { container.streaming.now }
        val stop = SessionCommand(STOP, Bundle.EMPTY)
        player = p
        val s = MediaSession.Builder(this, p)
            .setId("cast")
            .setSessionActivity(openPlayer())
            .setBitmapLoader(CacheBitmapLoader(OfflineArtwork(DataSourceBitmapLoader(this), container::offlineArtwork)))
            .setMediaButtonPreferences(listOf(CommandButton.Builder(CommandButton.ICON_STOP).setDisplayName(localized().getString(R.string.cast_stop)).setSessionCommand(stop).build()))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(stop).build())
                        .build()

                override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                    if (customCommand.customAction == STOP) container.connect.stopCast()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            })
            .build()
        session = s
        controller = MediaController.Builder(this, s.token)
            .setConnectionHints(Bundle().apply { putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true) })
            .buildAsync()
    }

    private fun openPlayer(): PendingIntent = PendingIntent.getActivity(
        this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private data class Shown(val device: String, val track: String?, val playing: Boolean)

    private fun build(status: CastStatus?): Notification {
        val res = localized().resources
        val track = status?.playback?.track
        val playing = status?.playback?.playing == true
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.media3_notification_small_icon)
            .setContentTitle(track?.title ?: res.getString(R.string.app_name))
            .setContentText(track?.artistLine)
            .setSubText(status?.device?.name)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openPlayer())
            .addAction(if (playing) MediaR.drawable.media3_icon_pause else MediaR.drawable.media3_icon_play, res.getString(if (playing) R.string.player_pause else R.string.action_play), action(if (playing) "pause" else "play", 3))
            .addAction(MediaR.drawable.media3_icon_next, res.getString(R.string.player_next), action("next", 4))
            .addAction(MediaR.drawable.media3_icon_stop, res.getString(R.string.cast_stop), action(STOP, 5))
            .apply { session?.let { setStyle(MediaStyleNotificationHelper.MediaStyle(it).setShowActionsInCompactView(0, 1, 2)) } }
            .build()
    }

    private fun action(name: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, CastService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    override fun onDestroy() {
        scope.cancel()
        controller?.let(MediaController::releaseFuture)
        session?.release()
        player?.release()
        session = null
        player = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "casting"
        private const val ID = 8
        private const val STOP = "stop"

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, CastService::class.java)) }
        }
    }
}
