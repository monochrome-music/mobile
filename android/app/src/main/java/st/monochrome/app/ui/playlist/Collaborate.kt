package st.monochrome.app.ui.playlist

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import st.monochrome.app.R
import st.monochrome.app.data.Menu
import st.monochrome.app.data.UserPlaylist
import st.monochrome.app.data.byId
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.MonoActions
import st.monochrome.app.ui.components.Artwork
import st.monochrome.app.ui.components.ConfirmDialog
import st.monochrome.app.ui.components.Loadable
import st.monochrome.app.ui.components.MessageState
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.ui.components.PillButton
import st.monochrome.app.ui.components.copyLink
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.InvitePreview
import st.monochrome.core.PlaylistMember
import st.monochrome.core.SharedInfo

private const val NAME_MAX = 64

private suspend fun MonoActions.attempt(block: suspend () -> Unit): Boolean = try {
    block()
    true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    toast(e.message?.let(::core) ?: str(R.string.core_request_failed))
    false
}

@Composable
private fun PlaylistMember.label(): String = name ?: stringResource(R.string.collab_unnamed)

@Composable
fun AddedBy(playlist: UserPlaylist, trackId: String) {
    val shared = playlist.shared ?: return
    if (shared.members.size < 2) return
    val member = shared.members.firstOrNull { it.id == shared.addedBy[trackId] } ?: return
    val label = stringResource(R.string.collab_added_by, member.label())
    Avatar(member, 22.dp, Modifier.semantics { contentDescription = label })
}

@Composable
private fun Avatar(member: PlaylistMember, size: Dp, modifier: Modifier = Modifier) {
    val initial = member.name?.trim()?.firstOrNull()?.uppercase()
    if (member.avatar != null || initial == null) {
        Artwork(member.avatar, modifier.size(size), circle = true)
        return
    }
    Box(modifier.size(size).clip(CircleShape).background(Mono.Elevated), contentAlignment = Alignment.Center) {
        Text(initial, fontSize = (size.value * 0.46f).sp, lineHeight = (size.value * 0.6f).sp, fontWeight = FontWeight.SemiBold, color = Mono.Text)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Mono.Raised,
        dragHandle = null,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
private fun MainButton(text: String, busy: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled && !busy,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Mono.Text,
            contentColor = Mono.OnText,
            disabledContainerColor = Mono.Elevated,
            disabledContentColor = Mono.Muted,
        ),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Mono.Muted, strokeWidth = 2.dp)
        else Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)

@Composable
private fun NameField(value: String, onChange: (String) -> Unit) {
    MonoTextField(
        value, { onChange(it.take(NAME_MAX)) }, stringResource(R.string.collab_your_name),
        Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        supportingText = stringResource(R.string.collab_your_name_hint),
    )
}

@Composable
private fun Point(icon: ImageVector, text: String) {
    Row {
        Icon(icon, null, tint = Mono.Muted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@Composable
fun CollaborateSheet(playlist: UserPlaylist, onLeave: () -> Unit, onDismiss: () -> Unit) {
    Sheet(onDismiss) {
        Text(stringResource(R.string.collab_title, playlist.name), style = MaterialTheme.typography.titleLarge)
        val shared = playlist.shared
        if (shared == null) StartSharing(playlist, onDismiss) else People(playlist, shared, onLeave)
    }
}

@Composable
private fun StartSharing(playlist: UserPlaylist, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val account by mono.container.account.user.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var nameless by remember { mutableStateOf<Boolean?>(null) }
    var typed by rememberSaveable { mutableStateOf<String?>(null) }
    val name = typed ?: account?.name.orEmpty()

    LaunchedEffect(account?.id) {
        if (account != null) nameless = runCatching { mono.container.shared.needsName() }.getOrDefault(false)
    }

    Hint(stringResource(R.string.collab_intro))
    Point(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.collab_point_edit))
    Point(Icons.Rounded.Group, stringResource(R.string.collab_point_seen))
    Point(Icons.Rounded.Wifi, stringResource(R.string.collab_point_online))
    if (account == null) {
        Hint(stringResource(R.string.collab_sign_in))
        MainButton(stringResource(R.string.action_sign_in)) {
            onDismiss()
            mono.openLogin()
        }
        return
    }
    if (nameless == true) NameField(name) { typed = it }
    MainButton(
        stringResource(R.string.collab_start),
        busy = busy || nameless == null,
        enabled = nameless != true || name.isNotBlank(),
    ) {
        busy = true
        scope.launch {
            mono.attempt { mono.container.shared.create(playlist.id, name.trim().takeIf { nameless == true }) }
            busy = false
        }
    }
}

@Composable
private fun People(playlist: UserPlaylist, shared: SharedInfo, onLeave: () -> Unit) {
    val mono = LocalMono.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<PlaylistMember?>(null) }

    fun change(done: Int? = null, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            if (mono.attempt(block) && done != null) mono.toast(mono.str(done))
            busy = false
        }
    }

    if (shared.owner) InviteLink(playlist, shared.invite, ::change)
    Column {
        Text(
            pluralStringResource(R.plurals.collab_people, shared.members.size, shared.members.size),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        shared.members.forEach { member ->
            MemberRow(member, onRemove = { removing = member }.takeIf { shared.owner && !member.owner })
        }
    }
    if (!shared.owner) PillButton(stringResource(R.string.collab_leave), onClick = onLeave)
    removing?.let { member ->
        ConfirmDialog(
            stringResource(R.string.collab_remove_title, member.label()),
            stringResource(R.string.collab_remove_body),
            stringResource(R.string.action_remove),
            onConfirm = {
                removing = null
                change { mono.container.shared.removeMember(playlist.id, member.id) }
            },
            onDismiss = { removing = null },
            destructive = true,
        )
    }
}

@Composable
private fun InviteLink(playlist: UserPlaylist, invite: String?, change: (Int?, suspend () -> Unit) -> Unit) {
    val mono = LocalMono.current
    val context = LocalContext.current
    val shared = mono.container.shared
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (invite == null) {
            Hint(stringResource(R.string.collab_link_off))
            PillButton(stringResource(R.string.collab_turn_on), icon = Icons.Rounded.Link) { change(null) { shared.setInvite(playlist.id, true) } }
            return@Column
        }
        val url = remember(invite) { Menu.link("join", invite) }
        Text(url, style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton(stringResource(R.string.collab_send_link), filled = true, icon = Icons.Rounded.Share) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, url)
                }
                context.startActivity(Intent.createChooser(send, null))
            }
            PillButton(stringResource(R.string.collab_copy_link), icon = Icons.Rounded.ContentCopy) {
                copyLink(context, url)
                mono.toast(mono.str(R.string.menu_link_copied))
            }
        }
        Hint(stringResource(R.string.collab_link_hint))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton(stringResource(R.string.collab_reset_link)) { change(R.string.collab_link_reset) { shared.setInvite(playlist.id, true) } }
            PillButton(stringResource(R.string.collab_turn_off)) { change(null) { shared.setInvite(playlist.id, false) } }
        }
    }
}

@Composable
private fun MemberRow(member: PlaylistMember, onRemove: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(member, 36.dp)
        Spacer(Modifier.width(12.dp))
        Text(member.label(), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        val tags = listOfNotNull(
            stringResource(R.string.collab_you).takeIf { member.you },
            stringResource(R.string.collab_owner).takeIf { member.owner },
        )
        if (tags.isNotEmpty()) Text(tags.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        if (onRemove != null) IconButton(onClick = onRemove) {
            Icon(Icons.Rounded.Close, stringResource(R.string.collab_remove_title, member.label()), tint = Mono.Muted, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun JoinSheet(code: String, onSignIn: () -> Unit, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val account by mono.container.account.user.collectAsStateWithLifecycle()
    var preview by remember(code) { mutableStateOf<Loadable<InvitePreview?>>(Loadable.Loading) }
    var attempt by remember { mutableStateOf(0) }

    LaunchedEffect(code, account?.id, attempt) {
        preview = Loadable.Loading
        preview = runCatching { mono.container.shared.preview(code) }
            .fold({ Loadable.Ready(it) }, { Loadable.Failed(it.message?.let(mono::core) ?: mono.str(R.string.core_request_failed)) })
    }

    Sheet(onDismiss) {
        when (val p = preview) {
            is Loadable.Loading -> Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp), color = Mono.Text, strokeWidth = 2.dp)
            }
            is Loadable.Failed -> MessageState(
                stringResource(R.string.playlist_load_failed),
                p.message,
                action = stringResource(R.string.action_retry),
                onAction = { attempt++ },
            )
            is Loadable.Ready -> when (val invite = p.value) {
                null -> MessageState(stringResource(R.string.collab_invalid_title), stringResource(R.string.collab_invalid_body), icon = Icons.Rounded.Link)
                else -> Invite(code, invite, signedIn = account != null, accountName = account?.name.orEmpty(), onSignIn, onDismiss)
            }
        }
    }
}

@Composable
private fun Invite(code: String, invite: InvitePreview, signedIn: Boolean, accountName: String, onSignIn: () -> Unit, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val scope = rememberCoroutineScope()
    val playlists by mono.playlists.state.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    var typed by rememberSaveable { mutableStateOf<String?>(null) }
    val name = typed ?: accountName
    val joined = invite.id?.let(playlists::byId)

    fun join() {
        busy = true
        scope.launch {
            mono.attempt {
                val id = joined?.id ?: mono.container.shared.join(code, name.trim().takeIf { invite.needsName })
                onDismiss()
                mono.openPlaylist(id)
            }
            busy = false
        }
    }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Artwork(invite.cover, Modifier.size(120.dp), radius = 6.dp)
        Spacer(Modifier.height(16.dp))
        Text(invite.name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            invite.ownerName?.let { stringResource(R.string.collab_invited_by, it) } ?: stringResource(R.string.collab_invited),
            style = MaterialTheme.typography.bodyMedium,
            color = Mono.Muted,
            textAlign = TextAlign.Center,
        )
        Text(
            pluralStringResource(R.plurals.common_song_count, invite.trackCount, invite.trackCount) + " · " +
                pluralStringResource(R.plurals.collab_people, invite.memberCount, invite.memberCount),
            style = MaterialTheme.typography.bodyMedium,
            color = Mono.Muted,
        )
    }
    Hint(stringResource(R.string.collab_join_hint))
    if (signedIn && invite.needsName) NameField(name) { typed = it }
    if (signedIn) MainButton(stringResource(R.string.collab_join), busy = busy, enabled = !invite.needsName || name.isNotBlank(), onClick = ::join)
    else MainButton(stringResource(R.string.collab_join_sign_in), onClick = onSignIn)
}
