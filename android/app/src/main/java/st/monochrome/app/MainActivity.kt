package st.monochrome.app

import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.runtime.MonotonicFrameClock
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import st.monochrome.app.data.ScrobbleHook
import st.monochrome.app.playback.PlayerConnection
import st.monochrome.app.ui.MonoRoot
import st.monochrome.app.ui.components.SteadyClock
import st.monochrome.app.ui.theme.MonoTheme

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val container = (app as MonoApp).container
    val player = PlayerConnection(app, container.library)
    val openPlayer = MutableStateFlow(false)

    override fun onCleared() = player.release()
}

class MainActivity : AppCompatActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        handle(intent)
        val clock = SteadyClock(AndroidUiDispatcher.CurrentThread[MonotonicFrameClock]!!, 34_000_000L)
        setContent(window.decorView.createLifecycleAwareWindowRecomposer(clock, lifecycle)) {
            MonoTheme {
                MonoRoot(vm.container, vm.player, vm.openPlayer)
            }
        }
        lifecycleScope.launch { vm.container.session.ensure(quiet = true) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onStart() {
        super.onStart()
        vm.container.sync.refreshIfStale()
        vm.container.connect.reconnect()
        vm.container.connect.resumeCast()
        vm.container.shared.setActive(true)
        vm.container.updater.onResume()
        vm.container.updater.checkIfDue()
    }

    override fun onStop() {
        vm.container.shared.setActive(false)
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val step = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> 0.05
            KeyEvent.KEYCODE_VOLUME_DOWN -> -0.05
            else -> return super.onKeyDown(keyCode, event)
        }
        val connect = vm.container.connect
        val volume = connect.casting.value?.playback?.volume ?: return super.onKeyDown(keyCode, event)
        connect.command("volume", (volume + step).coerceIn(0.0, 1.0))
        return true
    }

    private fun handle(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAYER, false) == true) vm.openPlayer.value = true
        val uri = intent?.data ?: return
        intent.data = null
        if (vm.container.account.handleCallback(uri)) return
        if (ScrobbleHook.handleCallback(uri)) return
        vm.container.menu.open(uri.toString())
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"
    }
}
