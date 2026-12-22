package st.monochrome.app.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import st.monochrome.core.CoverKind
import st.monochrome.core.CustomCovers
import st.monochrome.core.CustomCoversState
import st.monochrome.core.coverKey

private const val MAX_SIDE = 1200

object CoverArt {
    private var state by mutableStateOf(CustomCoversState(emptyMap(), emptyMap(), emptyMap()))

    internal fun update(next: CustomCoversState) {
        fun uris(m: Map<String, String>) = m.mapValues { Uri.fromFile(File(it.value)).toString() }
        state = CustomCoversState(uris(next.tracks), uris(next.albums), uris(next.urls))
    }

    fun of(url: String?, track: String? = null, album: String? = null): String? {
        val s = state
        return track?.let(s.tracks::get)
            ?: album?.let(s.albums::get)
            ?: url?.takeIf { s.urls.isNotEmpty() }?.let { s.urls[coverKey(it)] }
            ?: url
    }

    fun isCustom(kind: CoverKind, id: String): Boolean = (if (kind == CoverKind.TRACK) state.tracks else state.albums).containsKey(id)
}

val Track.cover: String? get() = CoverArt.of(artwork, id, albumId)
val Album.cover: String? get() = CoverArt.of(artwork, album = id)

data class CoverTarget(val kind: CoverKind, val id: String, val original: String?)

class Covers internal constructor(private val context: Context, private val core: CustomCovers, val state: StateFlow<CustomCoversState>) {
    val request = MutableStateFlow<CoverTarget?>(null)

    fun reset(target: CoverTarget) {
        core.reset(target.kind, target.id)
    }

    suspend fun save(target: CoverTarget, image: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            val request = ImageRequest.Builder(context).data(image).size(MAX_SIDE).scale(Scale.FILL).precision(Precision.INEXACT).allowHardware(false)
                .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).build()
            val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@withContext false
            val out = ByteArrayOutputStream()
            if (!square(result.image.toBitmap()).compress(Bitmap.CompressFormat.JPEG, 88, out)) return@withContext false
            core.set(target.kind, target.id, target.original, out.toByteArray())
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun square(b: Bitmap): Bitmap {
        val side = min(b.width, b.height)
        val crop = Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
        return if (side <= MAX_SIDE) crop else Bitmap.createScaledBitmap(crop, MAX_SIDE, MAX_SIDE, true)
    }
}
