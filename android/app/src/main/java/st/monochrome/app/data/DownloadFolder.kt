package st.monochrome.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import st.monochrome.core.DownloadFormat
import st.monochrome.core.MonoCore

private const val SPARE_BYTES = 64L * 1024 * 1024

class DownloadFolder(private val context: Context, private val core: MonoCore, private val downloads: Downloads) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val skipped: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val unconvertible: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val formats = Transcoder.supported
    private val scratch = File(context.cacheDir, "convert")
    @Volatile private var inUse: Set<String> = emptySet()
    private val _convert = MutableStateFlow(core.convertDownloads())
    val convert: StateFlow<Boolean> = _convert.asStateFlow()
    private val _converting = MutableStateFlow(false)
    val converting: StateFlow<Boolean> = _converting.asStateFlow()

    val folder: StateFlow<String?> = downloads.state.map { it.settings.folder }.stateIn(scope, SharingStarted.Eagerly, downloads.state.value.settings.folder)

    init {
        scope.launch { downloads.state.collect { if (_convert.value || (it.settings.folder != null && pending(it).isNotEmpty())) wake.trySend(Unit) } }
        scope.launch {
            scratch.deleteRecursively()
            for (u in wake) try {
                drain()
            } finally {
                _converting.value = false
            }
        }
    }

    fun choose(tree: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        skipped.clear()
        downloads.setFolder(tree.toString())
    }

    fun reset() = downloads.setFolder(null)

    fun setConvert(on: Boolean) {
        core.setConvertDownloads(on)
        formatChanged()
    }

    fun formatChanged() {
        _convert.value = core.convertDownloads()
        unconvertible.clear()
        wake.trySend(Unit)
    }

    fun setInUse(ids: Set<String>) {
        val before = inUse
        inUse = ids
        if (_convert.value && !ids.containsAll(before)) wake.trySend(Unit)
    }

    private fun format(): DownloadFormat? =
        core.dataSettings().format.takeIf { _convert.value && it != DownloadFormat.ORIGINAL && it in formats }

    private fun toConvert(): List<DownloadItem> = core.downloadsToConvert().filter { it.track.id !in unconvertible }

    fun label(tree: String): String? {
        val uri = Uri.parse(tree)
        val root = runCatching { DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)) }.getOrNull()
        val name = root?.let {
            runCatching {
                context.contentResolver.query(it, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
        }
        return name ?: runCatching { DocumentsContract.getTreeDocumentId(uri).substringAfter(':') }.getOrNull()?.ifEmpty { null }
    }

    private fun pending(s: DownloadsState) = s.items.filter { it.done && it.uri == null && it.track.id !in skipped }

    private suspend fun drain() {
        while (true) {
            val format = format()
            val waiting = if (format != null) toConvert() else emptyList()
            val item = waiting.firstOrNull { it.track.id !in inUse }
            if (item != null && format != null) {
                _converting.value = true
                if (!transcode(item, format) && item.track.id !in inUse) unconvertible += item.track.id
                continue
            }
            _converting.value = false
            val held = waiting.mapTo(HashSet()) { it.track.id }
            val state = downloads.state.value
            val tree = state.settings.folder?.let(Uri::parse) ?: return
            val next = pending(state).firstOrNull { it.track.id !in held } ?: return
            if (!move(tree, next.track.id)) skipped += next.track.id
        }
    }

    private suspend fun transcode(item: DownloadItem, format: DownloadFormat): Boolean {
        val id = item.track.id
        val original = item.path ?: return false
        val ext = if (format == DownloadFormat.OPUS) "opus" else "m4a"
        val needed = item.track.durationMs * Transcoder.BITRATE_KBPS / 8 * 3 + SPARE_BYTES
        if (minOf(context.cacheDir.usableSpace, context.filesDir.usableSpace) < needed) return false
        val out = File(scratch.apply { mkdirs() }, "${UUID.randomUUID()}.$ext")
        return try {
            if (!Transcoder.convert(File(original), out, format)) return false
            val seconds = Transcoder.durationUs(out) / 1_000_000.0
            val kbps = (out.length() * 8 / 1000 / seconds).roundToInt()
            if (!core.tagConverted(out.path, id) || id in inUse) return false
            downloads.replaceFile(id, original, out.path, ext, kbps)
        } catch (_: Exception) {
            false
        } finally {
            out.delete()
        }
    }

    private suspend fun move(tree: Uri, id: String): Boolean {
        val resolver = context.contentResolver
        val f = core.exportPlan(listOf(id), true, emptyList()).firstOrNull() ?: return false
        val src = File(f.source)
        if (!src.isFile) return false
        var doc: Uri? = null
        return try {
            runCatching { core.tagExport(src.path, id) }
            val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val parent = if (f.folder.isEmpty()) root else resolver.folder(root, f.folder)
            doc = DocumentsContract.createDocument(resolver, parent, mimeOf(f.name), f.name) ?: return false
            resolver.openOutputStream(doc)!!.use { o -> src.inputStream().use { it.copyTo(o) } }
            if (downloads.relocate(id, doc.toString())) true else {
                runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                true
            }
        } catch (_: Exception) {
            doc?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            false
        }
    }
}
