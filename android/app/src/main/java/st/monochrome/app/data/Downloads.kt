package st.monochrome.app.data

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import java.text.NumberFormat
import kotlinx.coroutines.flow.StateFlow
import st.monochrome.app.R
import st.monochrome.core.DownloadProgress
import st.monochrome.core.DownloadState
import st.monochrome.core.DownloadSummary
import st.monochrome.core.Downloads as CoreDownloads

typealias DownloadItem = st.monochrome.core.DownloadItem
typealias DownloadsState = st.monochrome.core.DownloadsState

class Downloads internal constructor(
    private val context: Context,
    private val core: CoreDownloads,
    val state: StateFlow<DownloadsState>,
    val progress: StateFlow<Map<String, DownloadProgress>>,
) {
    fun download(tracks: List<Track>) = core.download(tracks)

    fun remove(ids: List<String>) {
        val byId = state.value.byId
        val uris = ids.mapNotNull { byId[it]?.uri }
        core.remove(ids)
        drop(uris)
    }

    fun cancel(ids: List<String>) = core.cancel(ids)

    fun removeAll() {
        val uris = state.value.items.mapNotNull { it.uri }
        core.removeAll()
        drop(uris)
    }

    fun setFolder(tree: String?) = core.setFolder(tree)

    fun relocate(id: String, uri: String): Boolean = core.relocate(id, uri)

    fun replaceFile(id: String, original: String, path: String, format: String, bitrateKbps: Int?): Boolean = core.replaceFile(id, original, path, format, bitrateKbps)

    private fun drop(uris: List<String>) {
        if (uris.isEmpty()) return
        Thread {
            uris.forEach { u -> runCatching { delete(Uri.parse(u)) } }
        }.start()
    }

    private fun delete(doc: Uri) {
        val resolver = context.contentResolver
        DocumentsContract.deleteDocument(resolver, doc)
        val tree = DocumentsContract.getTreeDocumentId(doc)
        var dir = DocumentsContract.getDocumentId(doc).substringBeforeLast('/', "")
        while (dir.startsWith("$tree/")) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(doc, dir)
            val empty = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.count == 0 } ?: false
            if (!empty || !DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(doc, dir))) break
            dir = dir.substringBeforeLast('/', "")
        }
    }

    fun retryFailed() = core.retryFailed()

    fun localPath(id: String): String? = core.localPath(id)

    fun summary(ids: List<String>): DownloadSummary = core.summary(ids)

    fun setQuality(q: StreamQuality?) = core.setQuality(q)

    fun setDownloadLiked(on: Boolean) = core.setDownloadLiked(on)
}

private val byIdCache = IdentityCache<List<DownloadItem>, Map<String, DownloadItem>> { l -> l.associateBy { it.track.id } }

val DownloadsState.byId: Map<String, DownloadItem> get() = byIdCache(items)

val DownloadItem.done: Boolean get() = state == DownloadState.COMPLETED
val DownloadItem.active: Boolean get() = state == DownloadState.QUEUED || state == DownloadState.DOWNLOADING

fun DownloadsState.summaryOf(tracks: List<Track>): DownloadSummary {
    var completed = 0
    var pending = 0
    var failed = 0
    tracks.forEach {
        when (byId[it.id]?.state) {
            DownloadState.COMPLETED -> completed++
            DownloadState.QUEUED, DownloadState.DOWNLOADING -> pending++
            DownloadState.FAILED -> failed++
            null -> {}
        }
    }
    return DownloadSummary(tracks.size, completed, pending, failed)
}

fun DownloadsState.offlineAlbum(id: String): AlbumPage? {
    val tracks = items.filter { it.done && it.track.albumId == id }.map { it.track }
        .sortedWith(compareBy({ it.discNumber ?: 1 }, { it.trackNumber ?: 0 }))
    val first = tracks.firstOrNull() ?: return null
    return AlbumPage(Album(id = id, title = first.albumTitle.orEmpty(), artists = first.artists, artwork = first.artwork), tracks, null)
}

fun formatBytes(res: Resources, bytes: Long): String {
    val locale = res.configuration.locales[0]
    fun num(v: Double, digits: Int) = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = digits
        maximumFractionDigits = digits
    }.format(v)
    return when {
        bytes >= 1L shl 30 -> res.getString(R.string.size_gb, num(bytes / (1L shl 30).toDouble(), 1))
        bytes >= 1L shl 20 -> res.getString(R.string.size_mb, num(bytes / (1L shl 20).toDouble(), 0))
        bytes >= 1L shl 10 -> res.getString(R.string.size_kb, num(bytes / (1L shl 10).toDouble(), 0))
        else -> res.getString(R.string.size_bytes, num(bytes.toDouble(), 0))
    }
}

@Composable
fun formatBytes(bytes: Long): String = formatBytes(LocalResources.current, bytes)
