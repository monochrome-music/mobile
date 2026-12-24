package st.monochrome.app.playback

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID
import st.monochrome.app.R
import st.monochrome.app.data.ScrobbleHook
import st.monochrome.app.data.Track
import st.monochrome.app.i18n.UiText
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import st.monochrome.core.Cast
import st.monochrome.core.CastDevice
import st.monochrome.core.CastEnd
import st.monochrome.core.CastListener
import st.monochrome.core.CastStatus
import st.monochrome.core.Connect
import st.monochrome.core.ConnectListener
import st.monochrome.core.ConnectPlayback
import st.monochrome.core.ConnectStatus

interface ConnectReceiver {
    fun snapshot(): ConnectPlayback?
    fun onTakeover(playback: ConnectPlayback, play: Boolean)
    fun onRelease()
    fun onCommand(action: String, value: Double?)
}

class DeviceConnect(private val context: Context, private val connect: Connect, private val cast: Cast, private val quality: () -> String) {
    private val prefs = context.getSharedPreferences("connect", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    val deviceId: String = prefs.getString("device_id", null) ?: "android_${UUID.randomUUID()}".also {
        prefs.edit().putString("device_id", it).apply()
    }
    private val kind = if (context.resources.configuration.smallestScreenWidthDp >= 600) "tablet" else "phone"

    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _name = MutableStateFlow(prefs.getString("name", null) ?: Build.MODEL)
    val name: StateFlow<String> = _name.asStateFlow()
    private var account = EMPTY
    private val _casting = MutableStateFlow<CastStatus?>(null)
    val casting: StateFlow<CastStatus?> = _casting.asStateFlow()
    val finder = CastFinder(context)
    private var resume = false
    private var wasPlaying = false
    private var handed: String? = null
    private val _status = MutableStateFlow(EMPTY)
    val status: StateFlow<ConnectStatus> = _status.asStateFlow()
    val messages = MutableSharedFlow<UiText>(extraBufferCapacity = 4)

    var receiver: ConnectReceiver? = null

    init {
        connect.setListener(object : ConnectListener {
            override fun onStatus(status: ConnectStatus) {
                main.post {
                    if (_enabled.value) {
                        account = status
                        refresh()
                    }
                }
            }

            override fun onTakeover(playback: ConnectPlayback, play: Boolean) {
                main.post {
                    leaveCast()
                    receiver?.onTakeover(playback, play)
                }
            }

            override fun onRelease(byName: String?) {
                main.post {
                    leaveCast()
                    receiver?.onRelease()
                    messages.tryEmit(if (byName.isNullOrBlank()) UiText.Res(R.string.connect_playing_on_other_device) else UiText.Res(R.string.connect_playing_on_device, byName))
                }
            }

            override fun onCommand(action: String, value: Double?) {
                main.post { if (_casting.value != null) cast.command(action, value) else receiver?.onCommand(action, value) }
            }
        })
        cast.setListener(object : CastListener {
            override fun onStatus(status: CastStatus) {
                main.post { if (_casting.value != null) onCast(status) }
            }

            override fun onEnd(status: CastStatus, reason: CastEnd) {
                main.post { if (_casting.value != null) onCastEnd(status, reason) }
            }
        })
        if (_enabled.value) start()
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            SleepTimer.state.collectLatest { s ->
                val end = s.endsAt ?: return@collectLatest
                delay((end - SystemClock.elapsedRealtime() - 150).coerceAtLeast(0))
                if (_casting.value != null) {
                    cast.command("pause", null)
                    SleepTimer.cancel()
                }
            }
        }
    }

    private fun refresh() {
        val c = _casting.value
        _status.value = if (c == null) account else account.copy(
            devices = account.devices.map { it.copy(active = false) },
            active = c.device.id,
            activeName = c.device.name,
            remote = c.playback,
            remoteAtMs = c.atMs,
        )
    }

    private fun onCast(status: CastStatus) {
        val before = _casting.value?.session.orEmpty()
        if (before.isNotEmpty() && before != status.session && SleepTimer.consumeTrackEnd()) cast.command("pause", null)
        _casting.value = status
        refresh()
        ScrobbleHook.playback(status.playback.track, status.session, status.playback.playing && !status.buffering && !status.connecting)
        report(status.playback, false)
    }

    private fun onCastEnd(status: CastStatus, reason: CastEnd) {
        val play = resume || (reason == CastEnd.UNREACHABLE && wasPlaying)
        clearCast()
        receiver?.onTakeover(status.playback, play)
        val text = when (reason) {
            CastEnd.UNREACHABLE -> R.string.cast_unreachable
            CastEnd.LOST -> R.string.cast_lost
            CastEnd.FAILED -> R.string.cast_failed
            else -> return
        }
        messages.tryEmit(UiText.Res(text, status.device.name))
    }

    private fun clearCast() {
        _casting.value = null
        resume = false
        handed = null
        refresh()
    }

    private fun leaveCast() {
        if (_casting.value == null) return
        clearCast()
        cast.stop()
    }

    fun castTo(device: CastDevice) {
        val now = _casting.value
        if (now?.device?.id == device.id) return
        val local = receiver?.snapshot()
        val playback = when {
            now != null -> now.playback.at(now.atMs, now.buffering || now.connecting)
            account.remote?.track != null -> account.remote!!.at(account.remoteAtMs, false)
            else -> local
        }
        if (playback?.track == null) {
            messages.tryEmit(UiText.Res(R.string.cast_nothing_playing))
            return
        }
        wasPlaying = now == null && local?.playing == true
        resume = false
        handed = null
        receiver?.onRelease()
        _casting.value = CastStatus(device, true, true, playback, "", System.currentTimeMillis())
        refresh()
        cast.start(device, playback, quality())
        report(playback, !active)
        CastService.start(context)
    }

    private fun ConnectPlayback.at(ms: Long, frozen: Boolean): ConnectPlayback {
        if (!playing || frozen) return this
        val now = position + (System.currentTimeMillis() - ms).coerceAtLeast(0) / 1000.0
        return copy(position = if (duration > 0) now.coerceAtMost(duration) else now)
    }

    fun stopCast(playHere: Boolean = false) {
        resume = playHere
        cast.stop()
    }

    fun playLocal(playback: ConnectPlayback, item: String) {
        if (item == handed) return cast.command("play", null)
        handed = item
        cast.load(playback, quality())
    }

    fun reloadCast() {
        val c = _casting.value ?: return
        cast.load(c.playback.at(c.atMs, c.buffering || c.connecting), quality())
    }

    fun enqueue(tracks: List<Track>, next: Boolean) = cast.enqueue(tracks, next)

    fun moveItem(from: Int, to: Int) = cast.moveItem(from.toUInt(), to.toUInt())

    fun resumeCast() {
        if (_casting.value != null) cast.refresh()
    }

    private fun start() = connect.start(deviceId, _name.value, kind)

    fun setEnabled(on: Boolean) {
        if (on == _enabled.value) return
        _enabled.value = on
        prefs.edit().putBoolean("enabled", on).apply()
        if (on) start() else {
            connect.stop()
            account = EMPTY
            refresh()
        }
    }

    fun setName(value: String) {
        val n = value.trim().take(64)
        if (n.isEmpty() || n == _name.value) return
        _name.value = n
        prefs.edit().putString("name", n).apply()
        connect.rename(n)
    }

    fun reconnect() {
        if (_enabled.value) connect.reconnect()
    }

    val active: Boolean get() = _enabled.value && connect.isActive()

    fun report(playback: ConnectPlayback, claim: Boolean) {
        if (_enabled.value) connect.report(playback, claim)
    }

    fun command(action: String, value: Double? = null) = if (_casting.value != null) cast.command(action, value) else connect.command(action, value)

    fun transfer(to: String) {
        val c = _casting.value ?: return connect.transfer(to, receiver?.snapshot())
        if (to == deviceId) return stopCast(playHere = true)
        val playback = c.playback.at(c.atMs, c.buffering || c.connecting)
        report(playback, false)
        connect.transfer(to, playback)
        leaveCast()
    }

    companion object {
        private val EMPTY = ConnectStatus(false, emptyList(), null, null, null, 0L)
    }
}
