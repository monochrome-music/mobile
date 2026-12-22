package st.monochrome.app.playback

import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import java.io.File

@UnstableApi
class OfflineArtwork(private val base: BitmapLoader, private val saved: (String) -> File?) : BitmapLoader by base {
    override fun loadBitmap(uri: Uri) = base.loadBitmap(saved(uri.toString())?.let(Uri::fromFile) ?: uri)
}
