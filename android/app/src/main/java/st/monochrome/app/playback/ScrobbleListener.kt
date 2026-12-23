package st.monochrome.app.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import st.monochrome.app.data.ScrobbleHook
import st.monochrome.core.SmartPlaylists

class ScrobbleListener(private val player: Player, private val smart: SmartPlaylists) : Player.Listener {
    private var repeats = 0

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        repeats = if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) repeats + 1 else 0
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) smart.ended()
        report()
    }

    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_ENDED) smart.ended()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) = report()

    private fun report() {
        val item = player.currentMediaItem
        val session = "${item?.uid}:$repeats"
        ScrobbleHook.playback(item?.track, session, player.isPlaying)
        smart.playback(item?.track, session, player.isPlaying)
    }
}
