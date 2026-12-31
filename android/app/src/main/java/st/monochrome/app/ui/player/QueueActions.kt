package st.monochrome.app.ui.player

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import st.monochrome.app.R
import st.monochrome.app.data.byId
import st.monochrome.app.data.done
import st.monochrome.app.data.likedIds
import st.monochrome.app.ui.LocalMono

@Composable
fun QueueActions() {
    val mono = LocalMono.current
    val state by mono.player.state.collectAsStateWithLifecycle()
    val lib by mono.library.state.collectAsStateWithLifecycle()
    val downloads by mono.downloads.state.collectAsStateWithLifecycle()
    val tracks = state.queue.distinctBy { it.id }
    if (tracks.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Chip(Icons.AutoMirrored.Rounded.PlaylistAdd, stringResource(R.string.action_add_to_playlist)) { mono.addToPlaylist(tracks) }
        Chip(Icons.Rounded.FavoriteBorder, stringResource(R.string.queue_like_all)) {
            val unliked = tracks.filter { it.id !in lib.likedIds }
            if (unliked.isEmpty()) return@Chip mono.toast(mono.str(R.string.queue_all_liked))
            mono.library.setLiked(unliked, true)
            mono.toast(mono.plural(R.plurals.queue_added_to_liked, unliked.size, unliked.size))
        }
        Chip(Icons.Rounded.Download, stringResource(R.string.action_download)) {
            val missing = tracks.filter { downloads.byId[it.id]?.done != true }
            if (missing.isEmpty()) mono.toast(mono.str(R.string.queue_already_downloaded)) else mono.download(missing)
        }
        Chip(Icons.Rounded.ClearAll, stringResource(R.string.action_clear)) {
            mono.player.clearAll()
            mono.toast(mono.str(R.string.queue_cleared))
        }
    }
}

@Composable
private fun Chip(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50))
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = Color.White)
    }
}
