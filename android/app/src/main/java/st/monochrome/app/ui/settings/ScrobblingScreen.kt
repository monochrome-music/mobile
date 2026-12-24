package st.monochrome.app.ui.settings

import st.monochrome.app.i18n.coreString
import android.net.Uri
import st.monochrome.app.ui.components.GlassPage
import st.monochrome.app.ui.components.GlassTop
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import st.monochrome.app.data.ScrobbleHook
import st.monochrome.app.data.label
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.ConfirmDialog
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.ScrobbleAccount
import st.monochrome.core.ScrobbleService
import st.monochrome.core.ScrobbleState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import java.text.NumberFormat
import st.monochrome.app.R

private enum class ScrobbleDialog { LastFmLogin, LastFmKeys, ListenBrainz, Maloja }

@Composable
fun ScrobblingScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val mono = LocalMono.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by ScrobbleHook.state.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf<ScrobbleService?>(null) }
    var dialog by remember { mutableStateOf<ScrobbleDialog?>(null) }
    var disconnecting by remember { mutableStateOf<ScrobbleService?>(null) }
    var threshold by remember { mutableFloatStateOf(75f) }

    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) {
        ScrobbleHook.refresh()
        ScrobbleHook.state.value?.let { threshold = it.threshold.toFloat() }
        ScrobbleHook.core.flush()
    }
    LaunchedEffect(Unit) { ScrobbleHook.messages.collect { mono.toast(mono.text(it)) } }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (busy == null) ScrobbleHook.resumePending()
    }

    fun change(block: () -> Unit) {
        block()
        ScrobbleHook.refresh()
    }

    fun connect(service: ScrobbleService) {
        busy = service
        scope.launch {
            try {
                val url = ScrobbleHook.core.beginAuth(service)
                val dark = CustomTabColorSchemeParams.Builder().setToolbarColor(android.graphics.Color.BLACK).build()
                CustomTabsIntent.Builder()
                    .setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK)
                    .setDefaultColorSchemeParams(dark)
                    .setShowTitle(true)
                    .build()
                    .launchUrl(context, Uri.parse(url))
            } catch (e: Exception) {
                mono.toast(e.message?.let(mono::core) ?: mono.str(R.string.scrobbling_error_connect, service.label))
            } finally {
                busy = null
            }
        }
    }

    GlassPage(stringResource(R.string.settings_scrobbling_title), onBack = onBack) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(contentPadding)) {
            GlassTop()
            val s = state ?: return@Column
            Title(stringResource(R.string.scrobbling_group_general))
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.scrobbling_threshold_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text(NumberFormat.getPercentInstance(LocalConfiguration.current.locales[0]).format(threshold.toInt() / 100.0), style = MaterialTheme.typography.titleSmall, color = Mono.Muted)
                }
                Text(stringResource(R.string.scrobbling_threshold_detail), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                Slider(
                    value = threshold,
                    onValueChange = { threshold = it },
                    onValueChangeFinished = { change { ScrobbleHook.core.setThreshold(threshold.toInt().toUInt()) } },
                    valueRange = 10f..100f,
                    steps = 17,
                    colors = SliderDefaults.colors(thumbColor = Mono.Text, activeTrackColor = Mono.Text, inactiveTrackColor = Mono.Line),
                )
            }
            if (s.queued > 0u) {
                ScrobbleRow(
                    stringResource(R.string.scrobbling_queue_title),
                    pluralStringResource(R.plurals.scrobbling_queue_detail, s.queued.toInt(), s.queued.toInt()),
                ) {
                    RowAction(stringResource(R.string.action_retry)) { ScrobbleHook.core.flush() }
                }
            }
            listOf(ScrobbleService.SONOSPHERE, ScrobbleService.LAST_FM, ScrobbleService.LIBRE_FM).forEach { service ->
                val a = s.account(service) ?: return@forEach
                Line()
                Title(service.label)
                ScrobbleRow(
                    if (a.connected) stringResource(R.string.scrobbling_connected_as, a.username ?: service.label) else stringResource(R.string.scrobbling_not_connected),
                    if (a.connected) stringResource(R.string.scrobbling_connected_detail, service.label) else stringResource(R.string.scrobbling_not_connected_detail, service.label),
                ) {
                    when {
                        busy == service -> CircularProgressIndicator(Modifier.padding(8.dp).size(20.dp), color = Mono.Muted, strokeWidth = 2.dp)
                        a.connected -> RowAction(stringResource(R.string.scrobbling_disconnect), danger = true) { disconnecting = service }
                        else -> RowAction(stringResource(R.string.scrobbling_connect)) { if (busy == null) connect(service) }
                    }
                }
                if (a.connected) {
                    ToggleRow(stringResource(R.string.scrobbling_enable_title), stringResource(R.string.scrobbling_enable_detail, service.label), a.enabled) {
                        change { ScrobbleHook.core.setEnabled(service, it) }
                    }
                    ToggleRow(stringResource(R.string.scrobbling_love_on_like_title), stringResource(R.string.scrobbling_love_on_like_detail, service.label), a.loveOnLike) {
                        change { ScrobbleHook.core.setLoveOnLike(service, it) }
                    }
                } else if (service == ScrobbleService.LAST_FM) {
                    ScrobbleRow(stringResource(R.string.scrobbling_lastfm_password_title), stringResource(R.string.scrobbling_lastfm_password_detail), onClick = { dialog = ScrobbleDialog.LastFmLogin })
                }
                if (service == ScrobbleService.LAST_FM) {
                    ScrobbleRow(
                        stringResource(R.string.scrobbling_lastfm_keys_title),
                        stringResource(if (s.lastfmCustom) R.string.scrobbling_lastfm_keys_custom else R.string.scrobbling_lastfm_keys_detail),
                        onClick = { dialog = ScrobbleDialog.LastFmKeys },
                    )
                }
            }
            Line()
            Title("ListenBrainz")
            s.account(ScrobbleService.LISTEN_BRAINZ)?.let { a ->
                ScrobbleRow(
                    stringResource(R.string.scrobbling_listenbrainz_token),
                    if (a.connected) a.username?.let { stringResource(R.string.scrobbling_connected_as, it) } ?: stringResource(R.string.scrobbling_listenbrainz_token_saved) else stringResource(R.string.scrobbling_listenbrainz_token_hint),
                    onClick = { dialog = ScrobbleDialog.ListenBrainz },
                )
                if (a.connected) {
                    ToggleRow(stringResource(R.string.scrobbling_listenbrainz_enable_title), stringResource(R.string.scrobbling_listenbrainz_enable_detail), a.enabled) {
                        change { ScrobbleHook.core.setEnabled(ScrobbleService.LISTEN_BRAINZ, it) }
                    }
                    ToggleRow(stringResource(R.string.scrobbling_love_on_like_title), stringResource(R.string.scrobbling_love_on_like_detail, "ListenBrainz"), a.loveOnLike) {
                        change { ScrobbleHook.core.setLoveOnLike(ScrobbleService.LISTEN_BRAINZ, it) }
                    }
                    ScrobbleRow(stringResource(R.string.scrobbling_disconnect), stringResource(R.string.scrobbling_listenbrainz_disconnect_detail), onClick = { disconnecting = ScrobbleService.LISTEN_BRAINZ })
                }
            }
            Line()
            Title("Maloja")
            s.account(ScrobbleService.MALOJA)?.let { a ->
                ScrobbleRow(
                    stringResource(R.string.scrobbling_maloja_server),
                    if (a.connected) s.malojaUrl.removePrefix("https://") else stringResource(R.string.scrobbling_maloja_server_detail),
                    onClick = { dialog = ScrobbleDialog.Maloja },
                )
                if (a.connected) {
                    ToggleRow(stringResource(R.string.scrobbling_maloja_enable_title), stringResource(R.string.scrobbling_maloja_enable_detail), a.enabled) {
                        change { ScrobbleHook.core.setEnabled(ScrobbleService.MALOJA, it) }
                    }
                    ScrobbleRow(stringResource(R.string.scrobbling_disconnect), stringResource(R.string.scrobbling_maloja_disconnect_detail), onClick = { disconnecting = ScrobbleService.MALOJA })
                }
            }
            Spacer(Modifier.height(24.dp))

            val close = { dialog = null; ScrobbleHook.refresh() }
            when (dialog) {
                ScrobbleDialog.LastFmLogin -> LastFmLoginDialog(close)
                ScrobbleDialog.LastFmKeys -> LastFmKeysDialog(s, close)
                ScrobbleDialog.ListenBrainz -> ListenBrainzDialog(s, close)
                ScrobbleDialog.Maloja -> MalojaDialog(s, close)
                null -> {}
            }
            disconnecting?.let { service ->
                ConfirmDialog(
                    title = stringResource(R.string.scrobbling_disconnect_dialog_title, service.label),
                    body = stringResource(R.string.scrobbling_disconnect_dialog_body),
                    confirm = stringResource(R.string.scrobbling_disconnect),
                    destructive = true,
                    onConfirm = {
                        disconnecting = null
                        change { ScrobbleHook.core.disconnect(service) }
                    },
                    onDismiss = { disconnecting = null },
                )
            }
        }
    }
}

private fun ScrobbleState.account(service: ScrobbleService): ScrobbleAccount? = accounts.firstOrNull { it.service == service }

@Composable
private fun Title(title: String) {
    Text(
        title.uppercase(LocalConfiguration.current.locales[0]),
        style = MaterialTheme.typography.labelSmall,
        color = Mono.Muted,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun Line() {
    HorizontalDivider(color = Mono.Divider, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun ScrobbleRow(title: String, subtitle: String, onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
        trailing()
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ScrobbleRow(title, subtitle, onClick = { onChange(!checked) }) {
        Switch(checked = checked, onCheckedChange = onChange, colors = monoSwitchColors())
    }
}

@Composable
private fun RowAction(label: String, danger: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = if (danger) MaterialTheme.colorScheme.error else Mono.Text,
        modifier = Modifier.clickable(onClick = onClick).padding(8.dp),
    )
}

@Composable
private fun FormDialog(
    title: String,
    confirm: String,
    canConfirm: Boolean,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Mono.Raised,
        titleContentColor = Mono.Text,
        textContentColor = Mono.Muted,
        title = { Text(title) },
        text = { Column { content() } },
        confirmButton = {
            TextButton(enabled = canConfirm && !busy, onClick = onConfirm) { Text(confirm, color = if (canConfirm && !busy) Mono.Text else Mono.Faint) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = Mono.Muted) } },
    )
}

@Composable
private fun LastFmLoginDialog(onDone: () -> Unit) {
    val mono = LocalMono.current
    val scope = rememberCoroutineScope()
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    FormDialog(
        title = "Last.fm",
        confirm = stringResource(if (busy) R.string.scrobbling_signing_in else R.string.scrobbling_login),
        canConfirm = username.isNotBlank() && password.isNotEmpty(),
        busy = busy,
        onConfirm = {
            busy = true
            error = null
            scope.launch {
                try {
                    val name = ScrobbleHook.core.loginLastfm(username, password)
                    mono.toast(mono.str(R.string.scrobbling_toast_connected, "Last.fm", name))
                    onDone()
                } catch (e: Exception) {
                    error = e.message?.let(mono::core) ?: mono.str(R.string.scrobbling_error_sign_in)
                } finally {
                    busy = false
                }
            }
        },
        onDismiss = onDone,
    ) {
        Text(stringResource(R.string.scrobbling_lastfm_login_body), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(14.dp))
        MonoTextField(username, { username = it }, stringResource(R.string.scrobbling_username), Modifier.fillMaxWidth(), enabled = !busy)
        MonoTextField(
            password,
            { password = it },
            stringResource(R.string.scrobbling_password),
            Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation(),
            isError = error != null,
            supportingText = error,
            enabled = !busy,
        )
    }
}

@Composable
private fun LastFmKeysDialog(state: ScrobbleState, onDone: () -> Unit) {
    var custom by remember { mutableStateOf(state.lastfmCustom) }
    var key by remember { mutableStateOf(state.lastfmApiKey) }
    var secret by remember { mutableStateOf(state.lastfmApiSecret) }
    FormDialog(
        title = stringResource(R.string.scrobbling_lastfm_keys_title),
        confirm = stringResource(R.string.action_save),
        canConfirm = !custom || (key.isNotBlank() && secret.isNotBlank()),
        busy = false,
        onConfirm = {
            ScrobbleHook.core.setLastfmCredentials(custom, key, secret)
            onDone()
        },
        onDismiss = onDone,
    ) {
        Row(Modifier.fillMaxWidth().clickable { custom = !custom }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.scrobbling_lastfm_keys_toggle), style = MaterialTheme.typography.titleMedium, color = Mono.Text)
                Text(stringResource(R.string.scrobbling_lastfm_keys_detail), style = MaterialTheme.typography.bodyMedium)
            }
            Switch(checked = custom, onCheckedChange = { custom = it }, colors = monoSwitchColors())
        }
        if (custom) {
            Spacer(Modifier.height(14.dp))
            MonoTextField(key, { key = it }, stringResource(R.string.scrobbling_api_key), Modifier.fillMaxWidth())
            MonoTextField(
                secret,
                { secret = it },
                stringResource(R.string.scrobbling_api_secret),
                Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(),
                supportingText = stringResource(R.string.scrobbling_reconnect_hint),
            )
        }
    }
}

@Composable
private fun ListenBrainzDialog(state: ScrobbleState, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val res = LocalResources.current
    var token by remember { mutableStateOf(state.listenbrainzToken) }
    var url by remember { mutableStateOf(state.listenbrainzUrl) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    FormDialog(
        title = "ListenBrainz",
        confirm = stringResource(if (busy) R.string.scrobbling_checking else R.string.action_save),
        canConfirm = true,
        busy = busy,
        onConfirm = {
            busy = true
            error = null
            scope.launch {
                try {
                    ScrobbleHook.core.setListenbrainz(token, url)
                    onDone()
                } catch (e: Exception) {
                    error = e.message?.let(res::coreString) ?: res.getString(R.string.scrobbling_error_save_token)
                } finally {
                    busy = false
                }
            }
        },
        onDismiss = onDone,
    ) {
        Text(stringResource(R.string.scrobbling_listenbrainz_body), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(14.dp))
        MonoTextField(
            token,
            { token = it },
            stringResource(R.string.scrobbling_listenbrainz_token),
            Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            isError = error != null,
            supportingText = error ?: stringResource(R.string.scrobbling_listenbrainz_token_hint),
            enabled = !busy,
        )
        MonoTextField(
            url,
            { url = it },
            stringResource(R.string.scrobbling_listenbrainz_url),
            Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            supportingText = stringResource(R.string.scrobbling_listenbrainz_url_hint),
            enabled = !busy,
        )
    }
}

@Composable
private fun MalojaDialog(state: ScrobbleState, onDone: () -> Unit) {
    var url by remember { mutableStateOf(state.malojaUrl) }
    var key by remember { mutableStateOf(state.malojaKey) }
    FormDialog(
        title = "Maloja",
        confirm = stringResource(R.string.action_save),
        canConfirm = true,
        busy = false,
        onConfirm = {
            ScrobbleHook.core.setMaloja(url, key)
            onDone()
        },
        onDismiss = onDone,
    ) {
        Text(stringResource(R.string.scrobbling_maloja_body), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(14.dp))
        MonoTextField(
            url,
            { url = it },
            stringResource(R.string.scrobbling_maloja_url),
            Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            supportingText = stringResource(R.string.scrobbling_maloja_url_hint),
        )
        MonoTextField(
            key,
            { key = it },
            stringResource(R.string.scrobbling_api_key),
            Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            supportingText = stringResource(R.string.scrobbling_maloja_key_hint),
        )
    }
}
