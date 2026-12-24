package st.monochrome.app.ui.account

import android.net.Uri
import st.monochrome.app.ui.components.GlassPage
import st.monochrome.app.ui.components.GlassTop
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.ui.theme.Mono
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import st.monochrome.app.R

private enum class Mode { SignIn, SignUp, Reset }

@Composable
fun LoginScreen(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val account = mono.container.account
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var mode by rememberSaveable { mutableStateOf(Mode.SignIn) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    val emailValid = email.trim().let { it.length >= 3 && '@' in it && '.' in it.substringAfter('@') }
    val canSubmit = !busy && emailValid && when (mode) {
        Mode.SignIn -> password.isNotEmpty()
        Mode.SignUp -> password.length >= 8
        Mode.Reset -> true
    }

    fun run(block: suspend () -> Unit) {
        if (busy) return
        focus.clearFocus()
        busy = true
        error = null
        notice = null
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                error = e.message?.let(mono::core) ?: mono.str(R.string.error_generic)
            } finally {
                busy = false
            }
        }
    }

    fun submit() {
        if (!canSubmit) return
        when (mode) {
            Mode.SignIn -> run { account.signIn(email, password) }
            Mode.SignUp -> run {
                if (!account.signUp(email, password)) {
                    notice = mono.str(R.string.login_notice_verify_email)
                    mode = Mode.SignIn
                }
            }
            Mode.Reset -> run {
                account.requestPasswordReset(email)
                notice = mono.str(R.string.login_notice_reset_sent)
                mode = Mode.SignIn
            }
        }
    }

    fun social(provider: String) = run {
        val url = account.socialSignInUrl(provider)
        val dark = CustomTabColorSchemeParams.Builder().setToolbarColor(android.graphics.Color.BLACK).build()
        CustomTabsIntent.Builder()
            .setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK)
            .setDefaultColorSchemeParams(dark)
            .setShowTitle(true)
            .build()
            .launchUrl(context, Uri.parse(url))
    }

    GlassPage {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(contentPadding).imePadding(),
        ) {
            GlassTop()
            Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    when (mode) {
                        Mode.SignIn -> stringResource(R.string.action_sign_in)
                        Mode.SignUp -> stringResource(R.string.login_create_account)
                        Mode.Reset -> stringResource(R.string.login_reset_password)
                    },
                    style = MaterialTheme.typography.headlineLarge,
                )
                Text(
                    when (mode) {
                        Mode.Reset -> stringResource(R.string.login_reset_intro)
                        else -> stringResource(R.string.login_intro)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Mono.Muted,
                )
                Spacer(Modifier.height(4.dp))
                if (mode != Mode.Reset) {
                    ProviderButton(stringResource(R.string.login_continue_with, "Discord"), enabled = !busy) { social("discord") }
                    ProviderButton(stringResource(R.string.login_continue_with, "Google"), enabled = !busy) { social("google") }
                    ProviderButton(stringResource(R.string.login_continue_with, "GitHub"), enabled = !busy) { social("github") }
                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        HorizontalDivider(Modifier.weight(1f), color = Mono.Line)
                        Text(stringResource(R.string.login_or), style = MaterialTheme.typography.labelMedium, color = Mono.Faint, modifier = Modifier.padding(horizontal = 12.dp))
                        HorizontalDivider(Modifier.weight(1f), color = Mono.Line)
                    }
                }
                MonoTextField(
                    email, { email = it.trim() }, stringResource(R.string.login_email),
                    Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        imeAction = if (mode == Mode.Reset) ImeAction.Done else ImeAction.Next,
                        autoCorrectEnabled = false,
                    ),
                )
                if (mode != Mode.Reset) Box {
                    MonoTextField(
                        password, { password = it }, stringResource(R.string.login_password),
                        Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        supportingText = if (mode == Mode.SignUp) pluralStringResource(R.plurals.login_password_min_length, 8, 8) else null,
                    )
                    IconButton(onClick = { showPassword = !showPassword }, modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp)) {
                        Icon(
                            if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            if (showPassword) stringResource(R.string.login_hide_password) else stringResource(R.string.login_show_password),
                            tint = Mono.Muted,
                        )
                    }
                }
                error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Mono.Text) }
                Box(
                    Modifier.fillMaxWidth().height(50.dp).clip(CircleShape)
                        .background(if (canSubmit) Mono.Text else Mono.Elevated)
                        .clickable(enabled = canSubmit) { submit() },
                    contentAlignment = Alignment.Center,
                ) {
                    if (busy) CircularProgressIndicator(color = Mono.Muted, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                    else Text(
                        when (mode) {
                            Mode.SignIn -> stringResource(R.string.action_sign_in)
                            Mode.SignUp -> stringResource(R.string.login_create_account)
                            Mode.Reset -> stringResource(R.string.login_send_reset_link)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = if (canSubmit) Mono.OnText else Mono.Faint,
                    )
                }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    when (mode) {
                        Mode.SignIn -> {
                            TextButton(onClick = { mode = Mode.Reset; error = null }) { Text(stringResource(R.string.login_forgot_password), color = Mono.Muted) }
                            TextButton(onClick = { mode = Mode.SignUp; error = null; notice = null }) {
                                Text(stringResource(R.string.login_new_here), color = Mono.Text)
                            }
                        }
                        Mode.SignUp, Mode.Reset -> TextButton(onClick = { mode = Mode.SignIn; error = null }) {
                            Text(stringResource(R.string.login_have_account), color = Mono.Text)
                        }
                    }
                }
                Text(
                    stringResource(R.string.login_password_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    color = Mono.Faint,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp),
                )
            }
        }
    }
}

@Composable
private fun ProviderButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(50.dp).clip(CircleShape).background(Mono.Elevated)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = Mono.Text)
    }
}
