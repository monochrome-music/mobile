package st.monochrome.app.ui.account

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.ConfirmDialog
import st.monochrome.app.ui.theme.Mono
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import st.monochrome.app.R

private enum class Dialog { None, Edit, SignOut, Clear }

@Composable
fun AccountScreen(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val account = mono.container.account
    val sync = mono.container.sync
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val user by account.user.collectAsStateWithLifecycle()
    val profile by account.profile.collectAsStateWithLifecycle()
    val status by sync.status.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf(Dialog.None) }
    var alsoLocal by remember { mutableStateOf(false) }

    val u = user ?: return
    val name = profile?.displayName ?: u.name ?: profile?.username ?: stringResource(R.string.account_your_account)

    GlassPage(stringResource(R.string.account_title)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(contentPadding)) {
            GlassTop()
            Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Artwork(profile?.avatarUrl ?: u.image, Modifier.size(112.dp), circle = true)
                Spacer(Modifier.height(16.dp))
                Text(name, style = MaterialTheme.typography.headlineMedium)
                profile?.username?.let { Text(stringResource(R.string.profile_handle, it), style = MaterialTheme.typography.bodyLarge, color = Mono.Muted) }
                u.email?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Mono.Faint, modifier = Modifier.padding(top = 2.dp)) }
            }
            Section(stringResource(R.string.account_section_profile))
            Item(stringResource(R.string.account_edit_profile), stringResource(R.string.account_edit_profile_subtitle)) { dialog = Dialog.Edit }
            profile?.username?.let { handle ->
                Item(stringResource(R.string.account_view_my_profile), stringResource(R.string.profile_handle, handle)) { mono.openProfile(handle) }
                Item(stringResource(R.string.account_view_profile_web), "monochrome.st/user/@$handle") {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://monochrome.st/user/@" + Uri.encode(handle))))
                }
            }
            Divider()
            Section(stringResource(R.string.account_section_sync))
            Row(
                Modifier.fillMaxWidth().clickable(enabled = !status.syncing) { sync.syncNow() }.padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.account_sync_now), style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            status.syncing -> stringResource(R.string.account_syncing)
                            status.error != null -> mono.core(status.error!!)
                            status.lastSynced > 0 -> stringResource(
                                R.string.account_last_synced,
                                DateUtils.getRelativeTimeSpanString(status.lastSynced, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
                            )
                            else -> stringResource(R.string.account_sync_auto)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (status.error != null && !status.syncing) MaterialTheme.colorScheme.error else Mono.Muted,
                    )
                }
                if (status.syncing) CircularProgressIndicator(color = Mono.Muted, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            }
            Item(stringResource(R.string.account_clear_cloud), stringResource(R.string.account_clear_cloud_subtitle), danger = true) {
                alsoLocal = false
                dialog = Dialog.Clear
            }
            Divider()
            Section(stringResource(R.string.account_section_session))
            Item(stringResource(R.string.account_sign_out), stringResource(R.string.account_sign_out_subtitle)) { dialog = Dialog.SignOut }
            Spacer(Modifier.height(24.dp))
        }
    }

    when (dialog) {
        Dialog.Edit -> ProfileEditorDialog(profile, u.name, onDismiss = { dialog = Dialog.None })
        Dialog.SignOut -> ConfirmDialog(
            stringResource(R.string.account_sign_out_confirm_title),
            stringResource(R.string.account_sign_out_confirm_body),
            stringResource(R.string.account_sign_out),
            onConfirm = {
                dialog = Dialog.None
                scope.launch {
                    account.signOut()
                    mono.toast(mono.str(R.string.account_toast_signed_out))
                }
            },
            onDismiss = { dialog = Dialog.None },
        )
        Dialog.Clear -> ConfirmDialog(
            stringResource(R.string.account_clear_cloud_confirm_title),
            stringResource(R.string.account_clear_cloud_confirm_body),
            stringResource(R.string.action_clear),
            destructive = true,
            onConfirm = {
                dialog = Dialog.None
                val local = alsoLocal
                scope.launch {
                    runCatching { sync.clearCloud(local) }
                        .onSuccess {
                            account.signOut()
                            mono.toast(mono.str(R.string.account_toast_cloud_cleared))
                        }
                        .onFailure { mono.toast(it.message?.let(mono::core) ?: mono.str(R.string.account_toast_clear_failed)) }
                }
            },
            onDismiss = { dialog = Dialog.None },
            extra = {
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp).clickable { alsoLocal = !alsoLocal },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = alsoLocal,
                        onCheckedChange = { alsoLocal = it },
                        colors = CheckboxDefaults.colors(checkedColor = Mono.Text, checkmarkColor = Mono.Black, uncheckedColor = Mono.Faint),
                    )
                    Text(stringResource(R.string.account_clear_also_device), style = MaterialTheme.typography.bodyMedium, color = Mono.Text)
                }
            },
        )
        Dialog.None -> {}
    }
}

@Composable
private fun Section(title: String) {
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
private fun Item(title: String, subtitle: String, danger: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (danger) MaterialTheme.colorScheme.error else Mono.Text)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
        Spacer(Modifier.width(8.dp))
    }
}
