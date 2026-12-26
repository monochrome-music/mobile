package st.monochrome.app.ui.playlist

import androidx.compose.ui.res.pluralStringResource
import st.monochrome.app.R
import androidx.compose.ui.res.stringResource
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import st.monochrome.app.data.ImportEntry
import st.monochrome.app.data.ImportFormat
import st.monochrome.app.data.ParsedPlaylist
import st.monochrome.app.data.PlaylistIO
import st.monochrome.app.data.label
import st.monochrome.app.data.serviceName
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.ui.components.PillButton
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Mono

@Composable
fun ImportPlaylistButton() {
    var open by remember { mutableStateOf(false) }
    PillButton(stringResource(R.string.playlist_import_title), icon = Icons.Rounded.FileUpload) { open = true }
    if (open) PlaylistImportDialog { open = false }
}

private const val MISSING_SHOWN = 200

private class MissingReport(val playlistId: String, val name: String, val entries: List<ImportEntry>)

private val Formats = listOf(ImportFormat.CSV, ImportFormat.JSPF, ImportFormat.XSPF, ImportFormat.XML, ImportFormat.M3U)

@Composable
private fun hints(f: ImportFormat): List<String> = when (f) {
    ImportFormat.CSV -> listOf(
        stringResource(R.string.playlist_import_hint_spotify, "https://exportify.app/"),
        stringResource(R.string.playlist_import_hint_apple_music, "https://www.tunemymusic.com/transfer/spotify-to-apple-music"),
        stringResource(R.string.playlist_import_hint_csv_headers),
    )
    ImportFormat.JSPF -> listOf(stringResource(R.string.playlist_import_hint_jspf))
    ImportFormat.XSPF -> listOf(stringResource(R.string.playlist_import_hint_xspf))
    ImportFormat.XML -> listOf(stringResource(R.string.playlist_import_hint_xml))
    ImportFormat.M3U -> listOf(stringResource(R.string.playlist_import_hint_m3u))
}

private fun displayName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "playlist"

@Composable
private fun PlaylistImportDialog(onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var isPublic by remember { mutableStateOf(false) }
    var strictAlbum by remember { mutableStateOf(false) }
    var format by remember { mutableStateOf<ImportFormat?>(null) }
    var url by remember { mutableStateOf("") }
    var parsed by remember { mutableStateOf<ParsedPlaylist?>(null) }
    var fileName by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var current by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf(mono.str(R.string.playlist_import_preparing)) }
    var artist by remember { mutableStateOf("") }
    var report by remember { mutableStateOf<MissingReport?>(null) }
    val canImport = job == null && if (format == null) url.isNotBlank() else name.isNotBlank() && parsed != null

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        error = null
        scope.launch {
            val file = displayName(context, uri)
            val f = PlaylistIO.format(file) ?: format ?: ImportFormat.CSV
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
                        ?: throw IllegalStateException(mono.str(R.string.playlist_import_read_failed, f.label))
                    PlaylistIO.parse(f, text)
                }
            }
            result.onSuccess { p ->
                format = f
                parsed = p
                fileName = file
                if (name.isBlank()) name = p.name.ifBlank { file.substringBeforeLast('.') }.take(100)
                if (description.isEmpty()) description = p.description.take(500)
            }.onFailure {
                parsed = null
                fileName = null
                error = it.message?.let(mono::core) ?: mono.str(R.string.playlist_import_parse_failed, f.label)
            }
        }
    }

    suspend fun fromFile(trimmed: String, progress: (Int, Int, String, String) -> Unit): MissingReport {
        val p = checkNotNull(parsed)
        val r = mono.container.playlistIO.import(p, strictAlbum, progress)
        val lists = r.playlists.map { if (it.name.isEmpty()) it.copy(name = trimmed) else it }
        val created = withContext(Dispatchers.IO) {
            mono.playlists.createMany(lists, description, isPublic).firstOrNull()
                ?: mono.playlists.create(trimmed, r.tracks, description, p.cover, isPublic)
        }
        if (r.missing.isEmpty()) mono.toast(mono.plural(R.plurals.playlist_import_done, r.tracks.size, r.tracks.size))
        return MissingReport(created.id, trimmed, r.missing)
    }

    suspend fun fromLink(trimmed: String, progress: (Int, Int, String, String) -> Unit): MissingReport {
        val io = mono.container.playlistIO
        val r = io.importLink(url.trim(), progress)
        val called = trimmed.ifEmpty { r.title.take(100).ifBlank { r.link.serviceName } }
        val created = withContext(Dispatchers.IO) { io.createLinked(called, description, isPublic, r) }
        val partial = r.partial
        if (partial != null) mono.toast(mono.str(R.string.playlist_import_link_partial, NumberFormat.getInstance().format(partial.toInt()), r.link.serviceName))
        else if (r.missing.isEmpty()) mono.toast(mono.plural(R.plurals.playlist_import_done, r.tracks.size, r.tracks.size))
        return MissingReport(created.id, called, r.missing)
    }

    fun start() {
        val trimmed = name.trim()
        if (format != null && trimmed.isEmpty()) {
            error = mono.str(R.string.playlist_import_name_required)
            return
        }
        error = null
        current = 0
        total = if (format == null) 0 else parsed?.entries?.size ?: 0
        title = mono.str(R.string.playlist_import_preparing)
        artist = ""
        val progress = { c: Int, t: Int, ti: String, ar: String ->
            scope.launch {
                current = c
                total = t
                if (ti.isNotEmpty() || ar.isNotEmpty()) {
                    title = ti.ifEmpty { mono.str(R.string.playlist_import_unknown_track) }
                    artist = ar
                }
            }
            Unit
        }
        job = scope.launch {
            try {
                val done = if (format == null) fromLink(trimmed, progress) else fromFile(trimmed, progress)
                job = null
                if (done.entries.isEmpty()) {
                    onDismiss()
                    mono.openPlaylist(done.playlistId)
                } else {
                    report = done
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                job = null
                error = e.message?.let(mono::core) ?: mono.str(R.string.playlist_import_failed)
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        onDismiss()
    }

    val busy = job != null
    val r = report
    AlertDialog(
        onDismissRequest = { if (!busy && r == null) onDismiss() },
        properties = DialogProperties(dismissOnClickOutside = !busy && r == null),
        containerColor = Mono.Raised,
        titleContentColor = Mono.Text,
        title = { Text(if (r != null) stringResource(R.string.playlist_import_note) else stringResource(R.string.playlist_import_title)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    r != null -> {
                        MissingSongs(r.name, r.entries)
                    }
                    busy -> {
                        val file = format
                        Text(if (file == null) stringResource(R.string.playlist_import_title) else stringResource(R.string.playlist_import_progress_title, (parsed?.format ?: file).label), style = MaterialTheme.typography.titleLarge, color = Mono.Text)
                        Text(stringResource(R.string.playlist_import_progress_body), style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
                        if (file == null && total == 0) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp), color = Mono.Text, trackColor = Mono.Line)
                            Text(stringResource(R.string.playlist_import_link_reading), style = MaterialTheme.typography.titleMedium, color = Mono.Text)
                        } else {
                            LinearProgressIndicator(
                                progress = { if (total > 0) current / total.toFloat() else 0f },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                color = Mono.Text,
                                trackColor = Mono.Line,
                            )
                            Text("$current / $total", style = MaterialTheme.typography.labelMedium, color = Mono.Muted)
                            Text(title, style = MaterialTheme.typography.titleMedium, color = Mono.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (artist.isNotEmpty()) Text(artist, style = MaterialTheme.typography.bodySmall, color = Mono.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    else -> {
                        MonoTextField(
                            name, { name = it.take(100) }, stringResource(R.string.folders_field_name),
                            Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                        )
                        MonoTextField(
                            description, { description = it.take(500) }, stringResource(R.string.playlist_field_description),
                            Modifier.fillMaxWidth(),
                            singleLine = false,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        )
                        ToggleRow(stringResource(R.string.playlist_public), stringResource(R.string.playlist_public_body), isPublic) { isPublic = it }
                        Text(stringResource(R.string.playlist_import_link_or_file), style = MaterialTheme.typography.labelMedium, color = Mono.Muted)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            (listOf(null) + Formats).forEach { f ->
                                val on = f == format
                                Text(
                                    f?.label ?: stringResource(R.string.playlist_import_link),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (on) Color.Black else Mono.Text,
                                    modifier = Modifier.clip(CircleShape).background(if (on) Mono.Text else Mono.Elevated)
                                        .clickable { format = f; error = null }.padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                            }
                        }
                        val file = format
                        if (file == null) {
                            MonoTextField(
                                url, { url = it.take(2000); error = null }, stringResource(R.string.playlist_import_link_label),
                                Modifier.fillMaxWidth(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                            )
                            Text(stringResource(R.string.playlist_import_link_hint), style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
                            Text(stringResource(R.string.playlist_import_link_follow), style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
                        } else hints(file).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Mono.Muted) }
                        if (format == ImportFormat.CSV) ToggleRow(stringResource(R.string.playlist_import_strict_title), stringResource(R.string.playlist_import_strict_body), strictAlbum) { strictAlbum = it }
                        if (file != null) Row(verticalAlignment = Alignment.CenterVertically) {
                            PillButton(if (fileName == null) stringResource(R.string.playlist_import_choose_file) else stringResource(R.string.playlist_import_change_file), icon = Icons.Rounded.Description) {
                                picker.launch(arrayOf("*/*"))
                            }
                            val p = parsed
                            if (fileName != null && p != null) {
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(fileName ?: "", style = MaterialTheme.typography.titleSmall, color = Mono.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        pluralStringResource(R.plurals.common_song_count, p.entries.size, p.entries.size),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Mono.Muted,
                                    )
                                }
                            }
                        }
                        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        Text(stringResource(R.string.playlist_import_disclaimer), style = MaterialTheme.typography.bodySmall, color = Mono.Faint)
                    }
                }
            }
        },
        confirmButton = {
            when {
                r != null -> TextButton(onClick = {
                    onDismiss()
                    mono.openPlaylist(r.playlistId)
                }) { Text(stringResource(R.string.playlist_import_ok), color = Mono.Text) }
                !busy -> TextButton(enabled = canImport, onClick = ::start) {
                    Text(stringResource(R.string.playlist_import_action), color = if (canImport) Mono.Text else Mono.Faint)
                }
            }
        },
        dismissButton = {
            if (r == null) TextButton(onClick = ::cancel) { Text(stringResource(R.string.action_cancel), color = Mono.Muted) }
        },
    )
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Mono.Text)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = monoSwitchColors())
    }
}

@Composable
private fun MissingSongs(name: String, entries: List<ImportEntry>) {
    val mono = LocalMono.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(PlaylistIO.missingCsv(entries).toByteArray()) } }.isSuccess
            }
            mono.toast(mono.str(if (ok) R.string.playlist_import_missing_saved else R.string.playlist_import_missing_save_failed))
        }
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }

    Text(
        stringResource(R.string.playlist_import_missing_body),
        style = MaterialTheme.typography.bodyMedium,
        color = Mono.Muted,
    )
    Text(stringResource(R.string.playlist_import_missing_title), style = MaterialTheme.typography.titleMedium, color = Mono.Text)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Mono.Elevated).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        entries.take(MISSING_SHOWN).forEach { e ->
            Text(if (e.artist.isEmpty()) e.title else "${e.artist} - ${e.title}", style = MaterialTheme.typography.bodyMedium, color = Mono.Text)
        }
        if (entries.size > MISSING_SHOWN) Text("+${entries.size - MISSING_SHOWN}", style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton(if (copied) stringResource(R.string.playlist_import_copied) else stringResource(R.string.playlist_import_copy), icon = Icons.Rounded.ContentCopy) {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(mono.str(R.string.playlist_import_missing_clip_label), PlaylistIO.missingText(context.resources, name, entries)))
            copied = true
        }
        PillButton(stringResource(R.string.playlist_export_csv), icon = Icons.Rounded.FileDownload) { saveCsv.launch(PlaylistIO.missingFileName(name)) }
    }
}

@Composable
fun MissingSongsDialog(name: String, entries: List<ImportEntry>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Mono.Raised,
        titleContentColor = Mono.Text,
        title = { Text(stringResource(R.string.playlist_import_note)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MissingSongs(name, entries)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.playlist_import_ok), color = Mono.Text) } },
    )
}
