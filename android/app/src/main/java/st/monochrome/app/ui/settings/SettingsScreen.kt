package st.monochrome.app.ui.settings

import st.monochrome.app.playback.PlaybackSettings
import st.monochrome.app.data.HomePrefs
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import st.monochrome.app.BuildConfig
import st.monochrome.app.data.CatalogApi
import st.monochrome.app.data.StreamQuality
import st.monochrome.app.data.UpdateState
import st.monochrome.app.i18n.asString
import st.monochrome.app.data.formatBytes
import st.monochrome.app.ui.HomeSettingsRoute
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Mono
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalConfiguration
import st.monochrome.app.R
import st.monochrome.app.data.labelRes
import st.monochrome.app.data.detailRes

@Composable
fun SettingsScreen(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val context = LocalContext.current
    val lib by mono.library.state.collectAsStateWithLifecycle()
    val downloads by mono.downloads.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val user by mono.container.account.user.collectAsStateWithLifecycle()
    val profile by mono.container.account.profile.collectAsStateWithLifecycle()
    var cacheBytes by remember { mutableLongStateOf(-1L) }
    var scrobbling by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        cacheBytes = withContext(Dispatchers.IO) { mono.container.audioCache.cacheSpace }
    }
    if (scrobbling) return ScrobblingScreen(contentPadding) { scrobbling = false }

    GlassPage(stringResource(R.string.settings_title)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(contentPadding)) {
            GlassTop()
            Group(stringResource(R.string.settings_group_account))
            Row(
                Modifier.fillMaxWidth().clickable { if (user == null) mono.openLogin() else mono.openAccount() }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val u = user
                if (u != null) {
                    Artwork(profile?.avatarUrl ?: u.image, Modifier.size(44.dp), circle = true)
                    Spacer(Modifier.width(14.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (u == null) stringResource(R.string.action_sign_in) else profile?.displayName ?: u.name ?: profile?.username ?: stringResource(R.string.settings_account_fallback),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        if (u == null) stringResource(R.string.settings_account_signed_out_detail) else u.email ?: stringResource(R.string.settings_account_manage),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Mono.Muted,
                    )
                }
            }
            Divider()
            Group(stringResource(R.string.settings_group_display))
            Column(Modifier.fillMaxWidth().clickable { mono.openAppearance() }.padding(horizontal = 20.dp, vertical = 10.dp)) {
                Text(stringResource(R.string.settings_appearance_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.settings_appearance_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
            }
            LanguageRow()
            Divider()
            Group(stringResource(R.string.settings_group_streaming_quality))
            StreamQuality.entries.forEach { q ->
                Row(
                    Modifier.fillMaxWidth().clickable { mono.player.setQuality(q) }.padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(q.labelRes), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(q.detailRes), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                    }
                    RadioButton(
                        selected = lib.quality == q,
                        onClick = { mono.player.setQuality(q) },
                        colors = RadioButtonDefaults.colors(selectedColor = Mono.Text, unselectedColor = Mono.Faint),
                    )
                }
            }
            Group(stringResource(R.string.settings_group_mobile_quality))
            val mobileQuality by mono.container.streaming.mobile.collectAsStateWithLifecycle()
            (listOf<StreamQuality?>(null) + StreamQuality.entries).forEach { q ->
                Row(
                    Modifier.fillMaxWidth().clickable { mono.player.setMobileQuality(q) }.padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(q?.labelRes ?: R.string.settings_mobile_quality_same), style = MaterialTheme.typography.titleMedium)
                        Text(q?.let { stringResource(it.detailRes) } ?: stringResource(R.string.settings_download_quality_current, stringResource(lib.quality.labelRes)), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                    }
                    RadioButton(
                        selected = mobileQuality == q,
                        onClick = { mono.player.setMobileQuality(q) },
                        colors = RadioButtonDefaults.colors(selectedColor = Mono.Text, unselectedColor = Mono.Faint),
                    )
                }
            }
            Text(
                stringResource(R.string.settings_quality_applies_note),
                style = MaterialTheme.typography.bodySmall,
                color = Mono.Faint,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            Divider()
            Group(stringResource(R.string.settings_group_playback))
            Row(
                Modifier.fillMaxWidth().clickable { mono.player.setAutoplay(!lib.autoplay) }.padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_autoplay_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_autoplay_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
                Switch(
                    checked = lib.autoplay,
                    onCheckedChange = mono.player::setAutoplay,
                    colors = monoSwitchColors(),
                )
            }
            val playback = PlaybackSettings.get(LocalContext.current)
            val playbackConfig by playback.state.collectAsStateWithLifecycle()
            Row(
                Modifier.fillMaxWidth()
                    .clickable { playback.update { it.copy(stopOnSwipe = !it.stopOnSwipe) } }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_stop_on_swipe_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_stop_on_swipe_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
                Switch(
                    checked = playbackConfig.stopOnSwipe,
                    onCheckedChange = { on -> playback.update { it.copy(stopOnSwipe = on) } },
                    colors = monoSwitchColors(),
                )
            }
            val likeAlbumTracks by mono.container.homePrefs.flow(HomePrefs.LIKE_ALBUM_TRACKS).collectAsStateWithLifecycle()
            Row(
                Modifier.fillMaxWidth()
                    .clickable { mono.container.homePrefs.set(HomePrefs.LIKE_ALBUM_TRACKS, !likeAlbumTracks) }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_like_album_tracks_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_like_album_tracks_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
                Switch(
                    checked = likeAlbumTracks,
                    onCheckedChange = { mono.container.homePrefs.set(HomePrefs.LIKE_ALBUM_TRACKS, it) },
                    colors = monoSwitchColors(),
                )
            }
            Row(
                Modifier.fillMaxWidth().clickable(onClick = mono.openPlaybackSettings).padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_playback_more_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_playback_more_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
            }
            var lyricsProviders by remember { mutableStateOf(false) }
            if (lyricsProviders) st.monochrome.app.ui.player.LyricsProvidersSheet { lyricsProviders = false }
            Row(
                Modifier.fillMaxWidth().clickable { lyricsProviders = true }.padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lyrics_providers), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.lyrics_providers_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
            }
            Row(
                Modifier.fillMaxWidth().clickable { mono.navigate(HomeSettingsRoute) }.padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_home_page_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_home_page_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
            }
            AudioEffectsRow()
            Row(Modifier.fillMaxWidth().clickable { scrobbling = true }.padding(horizontal = 20.dp, vertical = 10.dp)) {
                Column {
                    Text(stringResource(R.string.settings_scrobbling_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_scrobbling_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
            }
            OfflineModeRow()
            Divider()
            Group(stringResource(R.string.settings_group_downloads))
            val downloadQuality = downloads.settings.quality
            (listOf<StreamQuality?>(null) + StreamQuality.entries).forEach { q ->
                Row(
                    Modifier.fillMaxWidth().clickable { mono.downloads.setQuality(q) }.padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(q?.labelRes ?: R.string.settings_download_quality_same), style = MaterialTheme.typography.titleMedium)
                        Text(q?.let { stringResource(it.detailRes) } ?: stringResource(R.string.settings_download_quality_current, stringResource(lib.quality.labelRes)), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                    }
                    RadioButton(
                        selected = downloadQuality == q,
                        onClick = { mono.downloads.setQuality(q) },
                        colors = RadioButtonDefaults.colors(selectedColor = Mono.Text, unselectedColor = Mono.Faint),
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().clickable { mono.downloads.setDownloadLiked(!downloads.settings.liked) }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_download_liked_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_download_liked_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
                Switch(
                    checked = downloads.settings.liked,
                    onCheckedChange = mono.downloads::setDownloadLiked,
                    colors = monoSwitchColors(),
                )
            }
            DownloadLocationRow()
            Text(
                pluralStringResource(R.plurals.settings_downloads_summary, downloads.completed, downloads.completed, formatBytes(downloads.totalBytes)),
                style = MaterialTheme.typography.bodySmall,
                color = Mono.Faint,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            RemoveDownloadsRow()
            Divider()
            Group(stringResource(R.string.settings_group_storage))
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_audio_cache_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (cacheBytes < 0) stringResource(R.string.settings_audio_cache_calculating) else stringResource(R.string.settings_audio_cache_usage, cacheBytes / 1_048_576.0, 768),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Mono.Muted,
                    )
                }
                Text(
                    stringResource(R.string.action_clear),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clickable {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val c = mono.container.audioCache
                                c.keys.toList().forEach { runCatching { c.removeResource(it) } }
                            }
                            cacheBytes = withContext(Dispatchers.IO) { mono.container.audioCache.cacheSpace }
                            mono.toast(mono.str(R.string.settings_toast_cache_cleared))
                        }
                    }.padding(8.dp),
                )
            }
            DataLinkRow()
            Divider()
            Group(stringResource(R.string.settings_group_advanced))
            Row(Modifier.fillMaxWidth().clickable(onClick = mono.openBlocked).padding(horizontal = 20.dp, vertical = 12.dp)) {
                Column {
                    Text(stringResource(R.string.settings_blocked_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_blocked_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
            }
            ApiRow()
            Divider()
            UpdatesSection()
            Divider()
            Group(stringResource(R.string.settings_group_about))
            Row(
                Modifier.fillMaxWidth().clickable {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://monochrome.st")))
                }.padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Column {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_about_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
            }
            Row(
                Modifier.fillMaxWidth().clickable {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://monochrome.st/donate")))
                }.padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Column {
                    Text(stringResource(R.string.settings_support_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_support_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Group(title: String) {
    Text(
        title.uppercase(LocalConfiguration.current.locales[0]),
        style = MaterialTheme.typography.labelSmall,
        color = Mono.Muted,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun Divider() {
    HorizontalDivider(color = Mono.Divider, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun UpdatesSection() {
    val updater = LocalMono.current.container.updater
    val state by updater.state.collectAsStateWithLifecycle()
    val auto by updater.auto.collectAsStateWithLifecycle()
    Group(stringResource(R.string.settings_group_updates))
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Column {
            Text(stringResource(R.string.settings_updates_current_title), style = MaterialTheme.typography.titleMedium)
            Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
    }
    if (!updater.enabled) {
        Text(
            stringResource(R.string.settings_updates_fdroid),
            style = MaterialTheme.typography.bodySmall,
            color = Mono.Faint,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        return
    }
    Row(
        Modifier.fillMaxWidth().clickable(enabled = state !is UpdateState.Checking) { updater.check() }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Column {
            Text(stringResource(R.string.settings_updates_check_title), style = MaterialTheme.typography.titleMedium)
            Text(
                when (val s = state) {
                    UpdateState.Checking -> stringResource(R.string.settings_updates_checking)
                    UpdateState.UpToDate -> stringResource(R.string.settings_updates_latest)
                    is UpdateState.Available -> stringResource(R.string.settings_updates_available, s.release.version)
                    is UpdateState.Downloading, is UpdateState.AwaitingPermission, is UpdateState.Installing -> stringResource(R.string.settings_updates_in_progress)
                    is UpdateState.Failed -> s.message.asString()
                    UpdateState.Idle -> stringResource(R.string.settings_updates_check_detail)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Mono.Muted,
            )
        }
    }
    Row(
        Modifier.fillMaxWidth().clickable { updater.setAuto(!auto) }.padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_updates_auto_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.settings_updates_auto_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
        Switch(checked = auto, onCheckedChange = updater::setAuto, colors = monoSwitchColors())
    }
}

@Composable
private fun ApiRow() {
    val mono = LocalMono.current
    val root by mono.container.apiRoot.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    val custom = root != CatalogApi.DEFAULT_API_ROOT
    Row(
        Modifier.fillMaxWidth().clickable { editing = true }.padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_api_title), style = MaterialTheme.typography.titleMedium)
            Text(if (custom) root.removePrefix("https://") else stringResource(R.string.settings_api_default), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
    }
    if (editing) ApiDialog(root, custom, onDismiss = { editing = false })
}

@Composable
private fun ApiDialog(root: String, custom: Boolean, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(if (custom) root else "") }
    var error by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!testing) onDismiss() },
        containerColor = Mono.Raised,
        titleContentColor = Mono.Text,
        textContentColor = Mono.Muted,
        title = { Text(stringResource(R.string.settings_api_dialog_title)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.settings_api_dialog_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(14.dp))
                MonoTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = "https://your-api.example.com",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    isError = error != null,
                    supportingText = error ?: if (testing) stringResource(R.string.settings_api_checking) else null,
                    enabled = !testing,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !testing,
                onClick = {
                    val n = CatalogApi.normalizeRoot(text)
                    if (n == null) {
                        if (text.isBlank()) {
                            mono.container.setApiRoot(null)
                            onDismiss()
                        } else error = mono.str(R.string.settings_api_error_invalid)
                        return@TextButton
                    }
                    testing = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching {
                                val req = Request.Builder().url("$n/catalog/search?q=test").header("Accept", "application/json").build()
                                mono.container.http.newCall(req).execute().use { r ->
                                    r.isSuccessful && r.body.string().trimStart().startsWith("{")
                                }
                            }.getOrDefault(false)
                        }
                        testing = false
                        if (ok) {
                            mono.container.setApiRoot(if (n == CatalogApi.DEFAULT_API_ROOT) null else n)
                            mono.toast(mono.str(R.string.settings_api_toast_saved))
                            onDismiss()
                        } else error = mono.str(R.string.settings_api_error_unreachable)
                    }
                },
            ) { Text(stringResource(R.string.action_save), color = Mono.Text) }
        },
        dismissButton = {
            Row {
                if (custom) TextButton(
                    enabled = !testing,
                    onClick = {
                        mono.container.setApiRoot(null)
                        mono.toast(mono.str(R.string.settings_api_toast_default))
                        onDismiss()
                    },
                ) { Text(stringResource(R.string.action_reset), color = Mono.Muted) }
                TextButton(enabled = !testing, onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = Mono.Muted) }
            }
        },
    )
}
