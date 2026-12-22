package st.monochrome.app.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import st.monochrome.app.data.StreamResolver
import st.monochrome.core.SourceChoice

class SourceChangedException : FileNotFoundException("Source changed")

@UnstableApi
class StreamKeys(private val resolver: StreamResolver) {
    private val open = ConcurrentHashMap<String, String>()

    fun key(spec: DataSpec): String {
        spec.key?.let { return it }
        val uri = spec.uri
        if (uri.scheme != SCHEME) return uri.toString()
        if (spec.position > 0) open[uri.toString()]?.let { return it }
        val id = uri.lastPathSegment.orEmpty()
        val wanted = resolver.choice(id)
        val used = if (wanted == SourceChoice.AUTOMATIC) null
        else runCatching { resolver.resolve(id, uri.quality) }.fold({ it.choice }, { wanted })
        return key(id, uri.quality, used).also { open[uri.toString()] = it }
    }

    fun resolve(spec: DataSpec): DataSpec {
        if (spec.uri.scheme != SCHEME) return spec
        val id = spec.uri.lastPathSegment ?: return spec
        val info = resolver.resolve(id, spec.uri.quality)
        if (spec.key != null && spec.key != key(id, spec.uri.quality, info.choice)) throw SourceChangedException()
        return spec.withUri(Uri.parse(info.url))
    }

    private val Uri.quality: String get() = getQueryParameter("q") ?: "lossless"

    private fun key(id: String, quality: String, choice: SourceChoice?): String {
        val base = Uri.Builder().scheme(SCHEME).authority("track").appendPath(id).appendQueryParameter("q", quality).build().toString()
        return if (choice == null || choice == SourceChoice.AUTOMATIC) base else "$base&only=${choice.name}"
    }
}
