package st.monochrome.app.playback

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import st.monochrome.core.CastDevice
import java.net.Inet4Address
import java.net.InetAddress

class CastFinder(private val context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val found = LinkedHashMap<String, CastDevice>()
    private val waiting = ArrayDeque<NsdServiceInfo>()
    private val tries = HashMap<String, Int>()
    private var resolving: String? = null
    private var listener: NsdManager.DiscoveryListener? = null
    private var users = 0

    private val _devices = MutableStateFlow<List<CastDevice>>(emptyList())
    val devices: StateFlow<List<CastDevice>> = _devices.asStateFlow()

    val allowed: Boolean
        get() = Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun start() {
        users++
        search()
    }

    fun stop() {
        users = (users - 1).coerceAtLeast(0)
        if (users > 0) return
        listener?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        listener = null
        waiting.clear()
    }

    fun search() {
        if (users == 0 || listener != null || !allowed) return
        val l = Discovery()
        listener = l
        tries.clear()
        runCatching { nsd?.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { listener = null }
    }

    private inner class Discovery : NsdManager.DiscoveryListener {
        private fun live(block: () -> Unit) {
            main.post { if (listener === this) block() }
        }

        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, code: Int) = live { listener = null }
        override fun onStopDiscoveryFailed(type: String, code: Int) = Unit

        override fun onServiceFound(info: NsdServiceInfo) = live {
            waiting.addLast(info)
            next()
        }

        override fun onServiceLost(info: NsdServiceInfo) = live {
            waiting.removeAll { it.serviceName == info.serviceName }
            if (found.remove(info.serviceName) != null) publish()
        }
    }

    private fun next() {
        if (resolving != null) return
        val info = waiting.removeFirstOrNull() ?: return
        val name = info.serviceName
        resolving = name
        val done = { device: CastDevice?, again: Boolean ->
            main.post {
                if (resolving == name) resolving = null
                if (device != null) {
                    found[name] = device
                    publish()
                } else if (again && listener != null && tries.merge(name, 1, Int::plus)!! < 4) {
                    main.postDelayed({
                        if (listener != null) {
                            waiting.addLast(info)
                            next()
                        }
                    }, 700)
                }
                next()
            }
        }
        @Suppress("DEPRECATION")
        runCatching {
            nsd?.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                    done(null, true)
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    done(device(info), false)
                }
            })
        }.onFailure { done(null, false) }
    }

    private fun device(info: NsdServiceInfo): CastDevice? {
        val host = address(info)?.hostAddress ?: return null
        val txt = info.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8).orEmpty() }
        val abilities = txt["ca"]?.toIntOrNull() ?: 0
        return CastDevice(
            id = "cast_" + (txt["id"]?.ifBlank { null } ?: info.serviceName),
            name = txt["fn"]?.ifBlank { null } ?: txt["md"]?.ifBlank { null } ?: info.serviceName,
            kind = if (abilities and 1 != 0) "tv" else "speaker",
            host = host,
            port = info.port.toUShort(),
        )
    }

    @Suppress("DEPRECATION")
    private fun address(info: NsdServiceInfo): InetAddress? {
        val all = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)
        return all.firstOrNull { it is Inet4Address } ?: all.firstOrNull()
    }

    private fun publish() {
        _devices.value = found.values.distinctBy { it.id }.sortedBy { it.name.lowercase() }
    }

    companion object {
        const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val TYPE = "_googlecast._tcp"
    }
}
