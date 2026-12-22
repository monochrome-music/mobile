package st.monochrome.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

class StreamingQuality(context: Context, private val library: Library) {
    private val prefs = context.getSharedPreferences("streaming", Context.MODE_PRIVATE)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val _mobile = MutableStateFlow(prefs.getString(MOBILE, null)?.let { name -> StreamQuality.entries.firstOrNull { it.name == name } })
    private val cellular = MutableStateFlow(connectivity?.getNetworkCapabilities(connectivity.activeNetwork)?.isCellular == true)

    val mobile: StateFlow<StreamQuality?> = _mobile.asStateFlow()
    val current: StateFlow<StreamQuality> = combine(library.state, _mobile, cellular) { l, m, c -> pick(l.quality, m, c) }
        .stateIn(CoroutineScope(SupervisorJob() + Dispatchers.Main), SharingStarted.Eagerly, now)

    val now: StreamQuality get() = pick(library.quality, _mobile.value, cellular.value)

    init {
        connectivity?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                cellular.value = caps.isCellular
            }
        })
    }

    fun setDefault(q: StreamQuality): StreamQuality {
        library.setQuality(q)
        return pick(q, _mobile.value, cellular.value)
    }

    fun setMobile(q: StreamQuality?): StreamQuality {
        prefs.edit().putString(MOBILE, q?.name).apply()
        _mobile.value = q
        return now
    }

    private fun pick(default: StreamQuality, mobile: StreamQuality?, cellular: Boolean) = mobile?.takeIf { cellular } ?: default

    private val NetworkCapabilities.isCellular: Boolean
        get() = hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !hasTransport(NetworkCapabilities.TRANSPORT_WIFI)

    private companion object {
        const val MOBILE = "mobile-quality"
    }
}
