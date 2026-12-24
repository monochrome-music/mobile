package st.monochrome.app.ui.player

import androidx.compose.ui.unit.Dp
import androidx.compose.material.icons.outlined.Speaker
import st.monochrome.app.ui.components.PressButton
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.TabletAndroid
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.R
import st.monochrome.app.playback.CastFinder
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.theme.LocalAccent
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.ConnectDevice

private fun deviceIcon(kind: String): ImageVector = when (kind) {
    "phone" -> Icons.Rounded.PhoneAndroid
    "tablet" -> Icons.Rounded.TabletAndroid
    "computer" -> Icons.Rounded.Computer
    "tv" -> Icons.Rounded.Tv
    else -> Icons.Rounded.Speaker
}

@Composable
fun DevicesButton(tint: Color = Color.White, size: Dp = 48.dp) {
    val mono = LocalMono.current
    val status by mono.player.connect.status.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val remote = status.remote != null
    PressButton(onClick = { open = true }, size = size) {
        Icon(Icons.Outlined.Speaker, stringResource(R.string.devices_button), tint = if (remote) LocalAccent.current.brighten() else tint.copy(alpha = if (status.devices.size > 1) 1f else 0.55f))
    }
    if (open) DevicesSheet { open = false }
}

private fun Color.brighten(): Color = Color(red + (1 - red) * 0.4f, green + (1 - green) * 0.4f, blue + (1 - blue) * 0.4f, alpha)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesSheet(onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val status by mono.player.connect.status.collectAsStateWithLifecycle()
    val casting by mono.player.connect.casting.collectAsStateWithLifecycle()
    val finder = mono.player.connect.finder
    val nearby by finder.devices.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(finder.allowed) }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = finder.allowed
        refused = !allowed
        finder.search()
    }
    DisposableEffect(finder) {
        finder.start()
        onDispose { finder.stop() }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = Mono.Raised, dragHandle = null) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Text(stringResource(R.string.devices_play_on_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(20.dp))
            HorizontalDivider(color = Mono.Divider)
            val devices = status.devices.sortedWith(compareByDescending<ConnectDevice> { it.active }.thenByDescending { it.isSelf })
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                val on = casting
                if (on != null) {
                    DeviceRow(on.device.name, on.device.kind, true, stringResource(if (on.connecting) R.string.cast_connecting else R.string.devices_playing)) {}
                    CastVolume(on.playback.volume) { mono.player.connect.command("volume", it) }
                    if (devices.none { it.isSelf }) DeviceRow(stringResource(R.string.cast_this_phone), "phone", false, null) {
                        mono.player.playHere()
                        onDismiss()
                    }
                }
                devices.forEach { d ->
                    DeviceRow(if (d.isSelf) stringResource(R.string.devices_this_device, d.name) else d.name, d.kind, d.active, if (d.active) stringResource(R.string.devices_playing) else null) {
                        if (!d.active) mono.player.transferTo(d.id)
                        onDismiss()
                    }
                }
                nearby.filter { it.id != on?.device?.id }.forEach { d ->
                    DeviceRow(d.name, d.kind, false, null) {
                        mono.player.castTo(d)
                        onDismiss()
                    }
                }
                if (!allowed) Row(
                    Modifier.fillMaxWidth().clickable { ask.launch(CastFinder.PERMISSION) }.padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DeviceIcon("tv", false)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.cast_find), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(if (refused) R.string.cast_find_denied else R.string.cast_find_hint), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                    }
                }
                if (nearby.isEmpty() && on == null && devices.size <= 1) Text(
                    stringResource(if (allowed) R.string.cast_empty_hint else R.string.devices_empty_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Mono.Muted,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun DeviceIcon(kind: String, active: Boolean) = Box(
    Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(if (active) Mono.Text else Mono.Elevated),
    contentAlignment = Alignment.Center,
) {
    Icon(deviceIcon(kind), null, tint = if (active) Mono.Raised else Mono.Text)
}

@Composable
private fun DeviceRow(name: String, kind: String, active: Boolean, detail: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !active, onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeviceIcon(kind, active)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = if (active) FontWeight.Bold else null, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
        if (active) Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = Mono.Text, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun CastVolume(volume: Double, onChange: (Double) -> Unit) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    val label = stringResource(R.string.cast_volume)
    Slider(
        value = dragged ?: volume.toFloat(),
        onValueChange = { dragged = it },
        onValueChangeFinished = {
            dragged?.let { onChange(it.toDouble()) }
            dragged = null
        },
        colors = SliderDefaults.colors(thumbColor = Mono.Text, activeTrackColor = Mono.Text, inactiveTrackColor = Mono.Elevated),
        modifier = Modifier.padding(horizontal = 20.dp).semantics { contentDescription = label },
    )
}

@Composable
fun RemoteBanner(modifier: Modifier = Modifier) {
    val mono = LocalMono.current
    val status by mono.player.connect.status.collectAsStateWithLifecycle()
    val remote = status.remote ?: return
    if (remote.track == null) return
    var open by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.1f))
            .clickable { open = true }
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(LocalAccent.current.brighten()))
        Spacer(Modifier.width(10.dp))
        Text(
            status.activeName?.let { stringResource(R.string.connect_playing_on_device, it) } ?: stringResource(R.string.connect_playing_on_other_device),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            stringResource(R.string.devices_play_here),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { mono.player.playHere() }.padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }
    if (open) DevicesSheet { open = false }
}
