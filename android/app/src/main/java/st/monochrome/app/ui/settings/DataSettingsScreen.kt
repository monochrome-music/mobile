package st.monochrome.app.ui.settings

import st.monochrome.app.ui.components.Quiet
import st.monochrome.app.ui.components.GlassItem
import st.monochrome.app.ui.components.GlassMenu
import android.content.Context
import st.monochrome.app.ui.components.GlassPage
import st.monochrome.app.ui.components.GlassTop
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import st.monochrome.app.AppContainer
import st.monochrome.app.data.Transcoder
import st.monochrome.app.data.done
import st.monochrome.app.data.formatBytes
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.ConfirmDialog
import st.monochrome.app.ui.components.monoSwitchColors
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.DownloadFormat
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.ImeAction
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.R

private val coverSizes = listOf(80, 160, 320, 640, 1280)

private val DownloadFormat.label: String
    get() = when (this) {
        DownloadFormat.ORIGINAL -> "FLAC"
        DownloadFormat.ALAC -> "Apple Lossless"
        DownloadFormat.AAC -> "AAC 256kbps"
        DownloadFormat.OPUS -> "Opus 256kbps"
        DownloadFormat.OPUS192 -> "Opus 192kbps"
        DownloadFormat.OPUS160 -> "Opus 160kbps"
    }

private val DownloadFormat.detail: Int
    @StringRes get() = when (this) {
        DownloadFormat.ORIGINAL -> R.string.data_settings_format_original_detail
        DownloadFormat.ALAC -> R.string.data_settings_format_alac_detail
        DownloadFormat.AAC -> R.string.data_settings_format_aac_detail
        DownloadFormat.OPUS, DownloadFormat.OPUS192, DownloadFormat.OPUS160 -> R.string.data_settings_format_opus_detail
    }

private enum class Backup { Library, Settings }

private enum class Naming { Folder, File }

@Composable
private fun TemplateDialog(title: String, tokens: String, value: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(value) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Mono.Raised,
        titleContentColor = Mono.Text,
        textContentColor = Mono.Muted,
        title = { Text(title) },
        text = {
            Column {
                Text(tokens, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(14.dp))
                MonoTextField(
                    value = text,
                    onValueChange = { text = it.take(200) },
                    label = title,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text(stringResource(R.string.action_save), color = Mono.Text) } },
        dismissButton = {
            Row {
                TextButton(onClick = { onSave("") }) { Text(stringResource(R.string.action_reset), color = Mono.Muted) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = Mono.Muted) }
            }
        },
    )
}

@Composable
fun DataSettingsScreen(contentPadding: PaddingValues) {
    val mono = LocalMono.current
    val context = LocalContext.current
    val core = mono.container.core
    val mover = mono.container.downloadFolder
    val scope = rememberCoroutineScope()
    val downloads by mono.downloads.state.collectAsStateWithLifecycle()
    val done = remember(downloads.items) { downloads.items.filter { it.done }.map { it.track.id } }
    val formats = remember { Transcoder.supported }
    var settings by remember { mutableStateOf(core.dataSettings()) }
    var cacheBytes by remember { mutableLongStateOf(-1L) }
    var resetting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pickingCover by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<Naming?>(null) }
    var exporting by remember { mutableStateOf<Backup?>(null) }
    var importing by remember { mutableStateOf<Backup?>(null) }

    LaunchedEffect(Unit) { cacheBytes = cacheSize(context, mono.container) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val kind = exporting
        exporting = null
        if (uri == null || kind == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val json = if (kind == Backup.Library) core.exportLibraryJson() else core.exportSettingsJson()
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray()) }
                }.isSuccess
            }
            mono.toast(mono.str(if (!ok) R.string.data_settings_toast_backup_failed else if (kind == Backup.Library) R.string.data_settings_toast_library_exported else R.string.data_settings_toast_settings_exported))
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val kind = importing
        importing = null
        if (uri == null || kind == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val json = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
                    if (kind == Backup.Library) core.importLibraryJson(json) else core.importSettingsJson(json)
                }.isSuccess
            }
            if (kind == Backup.Library) {
                mono.toast(mono.str(if (ok) R.string.data_settings_toast_library_imported else R.string.data_settings_toast_library_import_failed))
            } else {
                settings = core.dataSettings()
                mover.formatChanged()
                mono.toast(mono.str(if (ok) R.string.data_settings_toast_settings_imported else R.string.data_settings_toast_settings_import_failed))
            }
        }
    }

    fun backup(kind: Backup) {
        exporting = kind
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        save.launch("monochrome-${if (kind == Backup.Library) "library" else "settings"}-$date.json")
    }

    fun restore(kind: Backup) {
        importing = kind
        open.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
    }

    GlassPage(stringResource(R.string.data_settings_title)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState(), enabled = !busy).padding(contentPadding)) {
            GlassTop()
            DataGroup(stringResource(R.string.data_settings_group_backups))
            DataRow(stringResource(R.string.data_settings_library_backup_title), stringResource(R.string.data_settings_library_backup_detail)) {
                SmallButton(stringResource(R.string.data_settings_export)) { backup(Backup.Library) }
                SmallButton(stringResource(R.string.data_settings_import)) { restore(Backup.Library) }
            }
            DataRow(stringResource(R.string.data_settings_settings_backup_title), stringResource(R.string.data_settings_settings_backup_detail)) {
                SmallButton(stringResource(R.string.data_settings_export)) { backup(Backup.Settings) }
                SmallButton(stringResource(R.string.data_settings_import)) { restore(Backup.Settings) }
            }
            DataDivider()
            DataGroup(stringResource(R.string.data_settings_group_exported_files))
            formats.forEach { f ->
                val pick = {
                    core.setDownloadFormat(f)
                    settings = core.dataSettings()
                    mover.formatChanged()
                }
                DataRow(f.label, stringResource(f.detail), onClick = pick) {
                    RadioButton(
                        selected = settings.format == f,
                        onClick = pick,
                        colors = RadioButtonDefaults.colors(selectedColor = Mono.Text, unselectedColor = Mono.Faint),
                    )
                }
            }
            val convert by mover.convert.collectAsStateWithLifecycle()
            val canConvert = settings.format != DownloadFormat.ORIGINAL && settings.format in formats
            DataRow(
                stringResource(R.string.data_settings_convert_title),
                stringResource(if (canConvert) R.string.data_settings_convert_detail else R.string.data_settings_convert_pick),
                onClick = if (canConvert) ({ mover.setConvert(!convert) }) else null,
            ) {
                Switch(convert && canConvert, mover::setConvert, enabled = canConvert, colors = monoSwitchColors())
            }
            Text(
                stringResource(R.string.data_settings_formats_note),
                style = MaterialTheme.typography.bodySmall,
                color = Mono.Faint,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            DataRow(stringResource(R.string.data_settings_cover_size_title), stringResource(R.string.data_settings_cover_size_detail, settings.coverSize), onClick = { pickingCover = true }) {
                Box {
                    Quiet { IconButton(onClick = { pickingCover = true }) { Icon(Icons.Rounded.UnfoldMore, stringResource(R.string.data_settings_cover_size_title), tint = Mono.Muted) } }
                    GlassMenu(pickingCover, onDismissRequest = { pickingCover = false }) {
                        coverSizes.forEach { s ->
                            GlassItem(
                                text = { Text(stringResource(R.string.data_settings_cover_size_value, s), color = if (s == settings.coverSize) Mono.Text else Mono.Muted) },
                                onClick = {
                                    pickingCover = false
                                    core.setCoverSize(s)
                                    settings = core.dataSettings()
                                },
                            )
                        }
                    }
                }
            }
            DataRow(stringResource(R.string.data_settings_folder_template), settings.folderTemplate, onClick = { naming = Naming.Folder })
            DataRow(stringResource(R.string.data_settings_filename_template), settings.filenameTemplate, onClick = { naming = Naming.File })
            Text(
                stringResource(R.string.data_settings_template_note, remember(settings) { core.exportExample() }),
                style = MaterialTheme.typography.bodySmall,
                color = Mono.Faint,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            DataRow(
                stringResource(R.string.data_settings_export_all_title),
                if (done.isEmpty()) stringResource(R.string.data_settings_export_all_empty) else pluralStringResource(R.plurals.data_settings_export_all_detail, done.size, done.size),
            ) {
                if (done.isNotEmpty()) SmallButton(stringResource(R.string.data_settings_export)) { mono.container.exporter.request(done, true) }
            }
            DataDivider()
            DataGroup(stringResource(R.string.settings_group_storage))
            DataRow(stringResource(R.string.data_settings_cache_title), stringResource(R.string.data_settings_cache_detail, if (cacheBytes < 0) stringResource(R.string.settings_audio_cache_calculating) else formatBytes(cacheBytes))) {
                SmallButton(stringResource(R.string.data_settings_clear_cache)) {
                    scope.launch {
                        clearCaches(context, mono.container)
                        cacheBytes = cacheSize(context, mono.container)
                        mono.toast(mono.str(R.string.settings_toast_cache_cleared))
                    }
                }
            }
            DataRow(
                stringResource(R.string.data_settings_reset_title),
                stringResource(R.string.data_settings_reset_detail),
                danger = true,
                onClick = { resetting = true },
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    naming?.let { kind ->
        val folder = kind == Naming.Folder
        TemplateDialog(
            stringResource(if (folder) R.string.data_settings_folder_template else R.string.data_settings_filename_template),
            stringResource(if (folder) R.string.data_settings_folder_template_tokens else R.string.data_settings_filename_template_tokens),
            if (folder) settings.folderTemplate else settings.filenameTemplate,
            onSave = {
                naming = null
                if (folder) core.setFolderTemplate(it) else core.setFilenameTemplate(it)
                settings = core.dataSettings()
            },
            onDismiss = { naming = null },
        )
    }

    if (resetting) ConfirmDialog(
        stringResource(R.string.data_settings_reset_dialog_title),
        stringResource(R.string.data_settings_reset_dialog_body),
        stringResource(R.string.action_reset),
        onConfirm = {
            resetting = false
            busy = true
            scope.launch {
                core.resetLocalData()
                listOf("downloads", "api", "session", "stream_probes").forEach {
                    context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().apply()
                }
                mono.container.offline.setMode(false)
                clearCaches(context, mono.container)
                settings = core.dataSettings()
                mover.formatChanged()
                cacheBytes = cacheSize(context, mono.container)
                busy = false
                mono.toast(mono.str(R.string.data_settings_toast_reset))
            }
        },
        onDismiss = { resetting = false },
        destructive = true,
    )
}

@Composable
fun OfflineModeRow() {
    val mono = LocalMono.current
    val on by mono.container.offline.mode.collectAsStateWithLifecycle()
    DataRow(stringResource(R.string.data_settings_offline_title), stringResource(R.string.data_settings_offline_detail), onClick = { mono.container.offline.setMode(!on) }) {
        Switch(checked = on, onCheckedChange = mono.container.offline::setMode, colors = monoSwitchColors())
    }
}

@Composable
fun RemoveDownloadsRow() {
    val mono = LocalMono.current
    val state by mono.downloads.state.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    if (state.items.isEmpty()) return
    DataRow(stringResource(R.string.data_settings_remove_downloads_title), pluralStringResource(R.plurals.data_settings_remove_downloads_detail, state.completed, state.completed, formatBytes(state.totalBytes))) {
        SmallButton(stringResource(R.string.data_settings_remove_all), danger = true) { confirm = true }
    }
    if (confirm) ConfirmDialog(
        stringResource(R.string.data_settings_remove_downloads_dialog_title),
        stringResource(R.string.data_settings_remove_downloads_dialog_body),
        stringResource(R.string.data_settings_remove_all),
        onConfirm = {
            confirm = false
            mono.downloads.removeAll()
            mono.toast(mono.str(R.string.data_settings_toast_downloads_removed))
        },
        onDismiss = { confirm = false },
        destructive = true,
    )
}

@Composable
fun DownloadLocationRow() {
    val mono = LocalMono.current
    val state by mono.downloads.state.collectAsStateWithLifecycle()
    val mover = mono.container.downloadFolder
    val folder = state.settings.folder
    val selected = stringResource(R.string.data_settings_selected_folder)
    val name = remember(folder, selected) { folder?.let { mover.label(it) ?: selected } }
    val inFolder = state.items.count { it.uri != null }
    val failed by mover.failed.collectAsStateWithLifecycle()
    val example = remember { mono.container.core.exportExample() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            mover.choose(tree)
            mono.toast(mono.str(R.string.data_settings_toast_location_set, mover.label(tree.toString()) ?: mono.str(R.string.data_settings_selected_folder)))
        }
    }
    val choose = { runCatching { pick.launch(null) }; Unit }
    DataRow(
        stringResource(R.string.data_settings_location_title),
        if (name == null) stringResource(R.string.data_settings_location_in_app) else "$name/$example",
        onClick = choose,
    ) {
        if (folder != null) SmallButton(stringResource(R.string.data_settings_location_reset)) {
            mover.reset()
            mono.toast(mono.str(R.string.data_settings_toast_location_in_app))
        }
        SmallButton(stringResource(if (folder == null) R.string.data_settings_location_choose else R.string.data_settings_location_change), onClick = choose)
    }
    if (folder != null && failed > 0) Text(
        pluralStringResource(R.plurals.data_settings_location_failed, failed, failed),
        style = MaterialTheme.typography.bodySmall,
        color = Mono.Muted,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
    if (folder != null || inFolder > 0) Text(
        if (folder != null) stringResource(R.string.data_settings_location_note)
        else pluralStringResource(R.plurals.data_settings_location_left_behind, inFolder, inFolder),
        style = MaterialTheme.typography.bodySmall,
        color = Mono.Faint,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
}

@Composable
fun DataLinkRow() {
    val mono = LocalMono.current
    DataRow(stringResource(R.string.data_settings_title), stringResource(R.string.data_settings_link_detail), onClick = mono.openData)
}

private suspend fun cacheSize(context: Context, container: AppContainer): Long = withContext(Dispatchers.IO) {
    runCatching { container.audioCache.cacheSpace }.getOrDefault(0L) +
        dirSize(File(context.cacheDir, "images")) + dirSize(File(context.cacheDir, "http"))
}

private fun dirSize(dir: File): Long = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

private suspend fun clearCaches(context: Context, container: AppContainer) {
    val loader = SingletonImageLoader.get(context)
    loader.memoryCache?.clear()
    withContext(Dispatchers.IO) {
        val c = container.audioCache
        c.keys.toList().forEach { runCatching { c.removeResource(it) } }
        loader.diskCache?.clear()
        runCatching { container.http.cache?.evictAll() }
        container.core.streams().clearCache()
        File(context.cacheDir, "export").listFiles()?.forEach { it.delete() }
    }
}

@Composable
private fun DataGroup(title: String) {
    Text(
        title.uppercase(LocalConfiguration.current.locales[0]),
        style = MaterialTheme.typography.labelSmall,
        color = Mono.Muted,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun DataDivider() {
    HorizontalDivider(color = Mono.Divider, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun DataRow(
    title: String,
    subtitle: String,
    danger: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Mono.Muted)
        }
        trailing()
    }
}

@Composable
private fun SmallButton(text: String, danger: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = if (danger) MaterialTheme.colorScheme.error else Mono.Text,
        modifier = Modifier.clickable(onClick = onClick).padding(8.dp),
    )
}
