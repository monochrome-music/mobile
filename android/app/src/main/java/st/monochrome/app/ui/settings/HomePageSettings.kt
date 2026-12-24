package st.monochrome.app.ui.settings

import st.monochrome.app.ui.components.GlassPage
import st.monochrome.app.ui.components.GlassTop
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.data.HomePrefs
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Mono
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import st.monochrome.app.R

@Composable
fun HomePageSettingsScreen(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    GlassPage(stringResource(R.string.settings_home_page_title)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(contentPadding)) {
            GlassTop()
            Spacer(Modifier.height(12.dp))
            HomeToggle(HomePrefs.SONGS, R.string.home_settings_songs_title, R.string.home_settings_songs_detail)
            HomeToggle(HomePrefs.ALBUMS, R.string.home_settings_albums_title, R.string.home_settings_albums_detail)
            HomeToggle(HomePrefs.ARTISTS, R.string.home_settings_artists_title, R.string.home_settings_artists_detail)
            HomeToggle(HomePrefs.JUMP, R.string.home_settings_jump_title, R.string.home_settings_jump_detail)
            HomeToggle(HomePrefs.PICKS, R.string.home_settings_picks_title, R.string.home_settings_picks_detail)
            HomeToggle(HomePrefs.SHUFFLE, R.string.home_settings_shuffle_title, R.string.home_settings_shuffle_detail)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun HomeToggle(key: String, @StringRes title: Int, @StringRes subtitle: Int) {
    val prefs = LocalMono.current.container.homePrefs
    val on by prefs.flow(key).collectAsStateWithLifecycle()
    Row(
        Modifier.fillMaxWidth().clickable { prefs.set(key, !on) }.padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(subtitle), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
        Switch(checked = on, onCheckedChange = { prefs.set(key, it) }, colors = monoSwitchColors())
    }
}
