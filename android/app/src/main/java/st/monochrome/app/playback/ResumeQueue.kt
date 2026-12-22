package st.monochrome.app.playback

import android.content.Context
import android.content.Intent
import android.util.AtomicFile
import androidx.media3.common.Player
import androidx.media3.session.MediaButtonReceiver
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import st.monochrome.app.data.Track
import st.monochrome.core.decodeTrack

data class SavedQueue(val tracks: List<Track>, val index: Int, val positionMs: Long, val shuffle: Boolean, val repeat: Int)

object ResumeQueue {
    private const val BEFORE = 50
    private const val AFTER = 150

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "resume.json"))

    fun load(context: Context): SavedQueue? = runCatching {
        val json = JSONObject(synchronized(this) { file(context).readFully() }.decodeToString())
        val list = json.getJSONArray("tracks")
        val index = json.getInt("index")
        val tracks = (0 until list.length()).map { decodeTrack(list.getString(it)) }
        val current = tracks.getOrNull(index) ?: return null
        val kept = tracks.filterNotNull()
        SavedQueue(kept, kept.indexOfFirst { it === current }, json.getLong("position"), json.getBoolean("shuffle"), json.getInt("repeat"))
    }.getOrNull()

    fun save(context: Context, json: String) = runCatching {
        synchronized(this) {
            val f = file(context)
            val out = f.startWrite()
            try {
                out.write(json.encodeToByteArray())
                f.finishWrite(out)
            } catch (e: Exception) {
                f.failWrite(out)
                throw e
            }
        }
    }

    fun snapshot(player: Player): String? {
        if (player.mediaItemCount == 0) return null
        val at = player.currentMediaItemIndex
        val from = (at - BEFORE).coerceAtLeast(0)
        val to = (at + AFTER).coerceAtMost(player.mediaItemCount)
        val tracks = JSONArray()
        var index = 0
        for (i in from until to) {
            val encoded = player.getMediaItemAt(i).encodedTrack ?: continue
            if (i == at) index = tracks.length()
            tracks.put(encoded)
        }
        if (tracks.length() == 0) return null
        return JSONObject()
            .put("tracks", tracks)
            .put("index", index)
            .put("position", player.currentPosition.coerceAtLeast(0))
            .put("shuffle", player.shuffleModeEnabled)
            .put("repeat", player.repeatMode)
            .toString()
    }
}

class ResumeListener(private val context: Context, private val scope: CoroutineScope) : Player.Listener {
    private var job: Job? = null

    override fun onEvents(player: Player, events: Player.Events) {
        if (!events.containsAny(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED,
            )
        ) return
        val json = ResumeQueue.snapshot(player) ?: return
        val previous = job
        job = scope.launch(Dispatchers.IO) {
            previous?.join()
            ResumeQueue.save(context, json)
        }
    }
}

class ResumeReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean = ResumeQueue.load(context) != null
}
