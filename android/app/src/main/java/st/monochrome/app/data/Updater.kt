package st.monochrome.app.data

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import st.monochrome.app.BuildConfig
import st.monochrome.app.R
import st.monochrome.app.i18n.UiText

data class AppRelease(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    data class Downloading(val release: AppRelease, val progress: Float?) : UpdateState
    data class AwaitingPermission(val release: AppRelease) : UpdateState
    data class Installing(val release: AppRelease) : UpdateState
    data class Failed(val message: UiText, val release: AppRelease?) : UpdateState
}

object AppVersion {
    fun parse(raw: String): Pair<List<Int>, String?>? {
        val v = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        val core = v.substringBefore('-')
        val pre = v.substringAfter('-', "").ifEmpty { null }
        val parts = core.split('.').map { it.toIntOrNull() ?: return null }
        if (parts.isEmpty() || parts.size > 3) return null
        return (parts + List(3 - parts.size) { 0 }) to pre
    }

    fun compare(a: String, b: String): Int? {
        val (an, ap) = parse(a) ?: return null
        val (bn, bp) = parse(b) ?: return null
        for (i in 0 until 3) if (an[i] != bn[i]) return an[i].compareTo(bn[i])
        return when {
            ap == bp -> 0
            ap == null -> 1
            bp == null -> -1
            else -> ap.compareTo(bp)
        }
    }

    fun isNewer(candidate: String, current: String): Boolean = (compare(candidate, current) ?: 0) > 0
}

class Updater(private val context: Context, http: OkHttpClient) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val api = http
    private val files = http.newBuilder().cache(null).readTimeout(60, TimeUnit.SECONDS).build()
    private val dir = File(context.cacheDir, "updates")
    private var job: Job? = null
    private var pendingFile: File? = null

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    private val _prompt = MutableStateFlow(false)
    val prompt: StateFlow<Boolean> = _prompt

    private val _auto = MutableStateFlow(prefs.getBoolean(KEY_AUTO, true))
    val auto: StateFlow<Boolean> = _auto

    val installer: String? = installerPackage()
    val enabled: Boolean = installer !in FDROID

    init {
        dir.deleteRecursively()
    }

    fun setAuto(on: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO, on).apply()
        _auto.value = on
    }

    fun checkIfDue() {
        if (!enabled || !_auto.value || job?.isActive == true) return
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_CHECK, 0L) < CHECK_INTERVAL) return
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        check(manual = false)
    }

    fun check(manual: Boolean = true) {
        if (!enabled || job?.isActive == true) return
        if (_state.value is UpdateState.Installing || _state.value is UpdateState.AwaitingPermission) return
        _state.value = UpdateState.Checking
        job = scope.launch {
            val release = runCatching { withContext(Dispatchers.IO) { fetchLatest() } }.getOrNull()
            when {
                release == null -> {
                    _state.value = if (manual) UpdateState.Failed(UiText.Res(R.string.update_error_check), null) else UpdateState.Idle
                }
                !AppVersion.isNewer(release.version, BuildConfig.VERSION_NAME) -> {
                    _state.value = if (manual) UpdateState.UpToDate else UpdateState.Idle
                }
                else -> {
                    _state.value = UpdateState.Available(release)
                    _prompt.value = manual || prefs.getString(KEY_SKIPPED, null) != release.version
                }
            }
        }
    }

    fun later() {
        _prompt.value = false
    }

    fun skip(release: AppRelease) {
        prefs.edit().putString(KEY_SKIPPED, release.version).apply()
        _prompt.value = false
    }

    fun dismissError() {
        _prompt.value = false
        val s = _state.value
        if (s is UpdateState.Failed) _state.value = s.release?.let { UpdateState.Available(it) } ?: UpdateState.Idle
    }

    fun update(activity: Activity, release: AppRelease) {
        if (job?.isActive == true) return
        _prompt.value = true
        job = scope.launch {
            val file = File(dir, "Monochrome-${release.version}.apk")
            if (!(file.exists() && release.apkSize > 0 && file.length() == release.apkSize)) {
                _state.value = UpdateState.Downloading(release, null)
                val ok = runCatching { withContext(Dispatchers.IO) { download(release, file) } }.isSuccess
                if (!ok) {
                    file.delete()
                    _state.value = UpdateState.Failed(UiText.Res(R.string.update_error_download), release)
                    return@launch
                }
            }
            val problem = withContext(Dispatchers.IO) { verify(file) }
            if (problem != null) {
                file.delete()
                _state.value = UpdateState.Failed(UiText.Res(problem), release)
                return@launch
            }
            pendingFile = file
            if (!context.packageManager.canRequestPackageInstalls()) {
                _state.value = UpdateState.AwaitingPermission(release)
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
                )
                return@launch
            }
            install(release, file)
        }
    }

    fun onResume() {
        val s = _state.value as? UpdateState.AwaitingPermission ?: return
        val file = pendingFile ?: return
        if (context.packageManager.canRequestPackageInstalls()) {
            scope.launch { install(s.release, file) }
        } else {
            _state.value = UpdateState.Failed(UiText.Res(R.string.update_error_permission), s.release)
        }
    }

    fun onInstallStatus(intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val release = (_state.value as? UpdateState.Installing)?.release
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm == null) {
                    _state.value = UpdateState.Failed(UiText.Res(R.string.update_error_install), release)
                    return
                }
                runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { _state.value = UpdateState.Failed(UiText.Res(R.string.update_error_install), release) }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                cleanup()
                _prompt.value = false
                _state.value = UpdateState.Idle
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                cleanup()
                _state.value = release?.let { UpdateState.Available(it) } ?: UpdateState.Idle
            }
            else -> {
                cleanup()
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                val text = when (status) {
                    PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> UiText.Res(R.string.update_error_signature)
                    PackageInstaller.STATUS_FAILURE_STORAGE -> UiText.Res(R.string.update_error_storage)
                    else -> if (message.isNullOrBlank()) UiText.Res(R.string.update_error_install) else UiText.Res(R.string.update_error_install_detail, message)
                }
                _state.value = UpdateState.Failed(text, release)
                _prompt.value = true
            }
        }
    }

    private suspend fun install(release: AppRelease, file: File) {
        _state.value = UpdateState.Installing(release)
        val ok = runCatching { withContext(Dispatchers.IO) { commit(file) } }.isSuccess
        file.delete()
        pendingFile = null
        if (!ok) _state.value = UpdateState.Failed(UiText.Res(R.string.update_error_install), release)
    }

    private fun commit(file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_OTHER)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(context, UpdateReceiver::class.java).setAction(ACTION_STATUS)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    private fun cleanup() {
        pendingFile?.delete()
        pendingFile = null
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun savedRepo(): String =
        prefs.getString(KEY_REPO, null)?.takeIf { prefs.getString(KEY_REPO_FROM, null) == REPO && REPO_NAME.matches(it) } ?: REPO

    private fun namedRepo(repo: String): String? = runCatching {
        val req = Request.Builder().url("$SITE/$repo/releases/latest/download/source.json")
            .header("Cache-Control", "no-cache")
            .build()
        api.newCall(req).execute().use { r -> if (r.isSuccessful) JSONObject(r.body.string()).optString("repository") else null }
            ?.takeIf { REPO_NAME.matches(it) }
    }.getOrNull()

    private fun currentRepo(): String {
        val saved = savedRepo()
        val next = namedRepo(saved) ?: return saved
        if (next.equals(saved, ignoreCase = true) || !next.equals(namedRepo(next), ignoreCase = true)) return saved
        prefs.edit().putString(KEY_REPO, next).putString(KEY_REPO_FROM, REPO).apply()
        return next
    }

    private fun fetchLatest(): AppRelease? {
        val req = Request.Builder().url("$API/repos/${currentRepo()}/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("Cache-Control", "no-cache")
            .build()
        val body = api.newCall(req).execute().use { r -> if (r.isSuccessful) r.body.string() else null } ?: return null
        val json = JSONObject(body)
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
        val version = json.optString("tag_name").removePrefix("v").ifEmpty { return null }
        val assets = json.optJSONArray("assets") ?: return null
        val list = (0 until assets.length()).map { assets.getJSONObject(it) }
        val asset = list.firstOrNull { it.optString("name") == "Monochrome-$version.apk" }
            ?: list.firstOrNull { it.optString("name").endsWith(".apk") }
            ?: return null
        return AppRelease(
            version = version,
            notes = plainNotes(json.optString("body")),
            apkUrl = asset.optString("browser_download_url").ifEmpty { return null },
            apkSize = asset.optLong("size"),
        )
    }

    private fun plainNotes(body: String): String = body.replace("\r\n", "\n").lines().joinToString("\n") { line ->
        line.trimEnd()
            .replace(Regex("^#{1,6}\\s*"), "")
            .replace(Regex("^(\\s*)[*-]\\s+"), "$1• ")
            .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
    }.replace(Regex("\n{3,}"), "\n\n").trim().let { if (it.length > MAX_NOTES) it.take(MAX_NOTES).trimEnd() + "…" else it }

    private suspend fun download(release: AppRelease, file: File) {
        dir.mkdirs()
        val tmp = File(dir, file.name + ".part")
        val req = Request.Builder().url(release.apkUrl).build()
        files.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            val total = r.body.contentLength().takeIf { it > 0 } ?: release.apkSize
            var read = 0L
            var shown = -1
            r.body.byteStream().use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        if (total > 0) {
                            val pct = (read * 100 / total).toInt()
                            if (pct != shown) {
                                shown = pct
                                withContext(Dispatchers.Main) { _state.value = UpdateState.Downloading(release, read / total.toFloat()) }
                            }
                        }
                    }
                }
            }
            if (total > 0 && read != total) error("Incomplete download")
        }
        if (!tmp.renameTo(file)) error("Rename failed")
    }

    private fun verify(file: File): Int? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(file.path, flags) ?: return R.string.update_error_invalid
        if (archive.packageName != context.packageName) return R.string.update_error_invalid
        val mine = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull() ?: return null
        val a = signatures(archive)
        val b = signatures(mine)
        if (a.isNotEmpty() && b.isNotEmpty() && a != b) return R.string.update_error_signature
        return null
    }

    private fun signatures(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        return sigs?.map { it.toCharsString() }?.toSet().orEmpty()
    }

    private fun installerPackage(): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 30) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getInstallerPackageName(context.packageName)
        }
    }.getOrNull()

    companion object {
        const val ACTION_STATUS = "st.monochrome.app.UPDATE_STATUS"
        private const val REPO = "monochrome-music/mobile"
        private const val SITE = "https://github.com"
        private const val API = "https://api.github.com"
        private val REPO_NAME = Regex("[A-Za-z0-9-]{1,39}/(?!\\.{1,2}$)[A-Za-z0-9._-]{1,100}")
        private const val KEY_REPO = "repo"
        private const val KEY_REPO_FROM = "repo-from"
        private const val KEY_AUTO = "auto-check"
        private const val KEY_LAST_CHECK = "last-check"
        private const val KEY_SKIPPED = "skipped-version"
        private const val CHECK_INTERVAL = 6L * 60 * 60 * 1000
        private const val MAX_NOTES = 4000
        private val FDROID = setOf("org.fdroid.fdroid", "org.fdroid.basic")
    }
}

class UpdateReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Updater.ACTION_STATUS) return
        (context.applicationContext as st.monochrome.app.MonoApp).container.updater.onInstallStatus(intent)
    }
}
