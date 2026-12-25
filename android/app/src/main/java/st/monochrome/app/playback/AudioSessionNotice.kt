package st.monochrome.app.playback

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.media3.common.C
import androidx.media3.common.Player

class AudioSessionNotice(private val context: Context, private var id: Int) : Player.Listener {
    private var open = false

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady) open()
    }

    override fun onAudioSessionIdChanged(audioSessionId: Int) {
        if (audioSessionId == id) return
        val wasOpen = open
        close()
        id = audioSessionId
        if (wasOpen) open()
    }

    private fun open() {
        if (open || id == C.AUDIO_SESSION_ID_UNSET) return
        open = true
        send(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
    }

    fun close() {
        if (!open) return
        open = false
        send(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
    }

    private fun send(action: String) = context.sendBroadcast(
        Intent(action)
            .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, id)
            .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
            .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC),
    )
}
