package st.monochrome.app.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import st.monochrome.app.AppContainer
import st.monochrome.app.data.cover

class QueueWatch(private val player: Player, private val container: AppContainer, scope: CoroutineScope) : Player.Listener {
    init {
        player.addListener(this)
        scope.launch { container.covers.state.collect { refreshCovers() } }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (!events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) return
        container.downloadFolder.setInUse(
            listOf(player.currentMediaItemIndex, player.nextMediaItemIndex)
                .filter { it != C.INDEX_UNSET && it < player.mediaItemCount }
                .mapTo(HashSet()) { player.getMediaItemAt(it).mediaId },
        )
    }

    fun release() {
        player.removeListener(this)
        container.downloadFolder.setInUse(emptySet())
    }

    private fun refreshCovers() {
        for (i in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(i)
            val cover = item.track?.cover?.let(Uri::parse)
            if (cover == item.mediaMetadata.artworkUri) continue
            player.replaceMediaItem(i, item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(cover).build()).build())
        }
    }
}
