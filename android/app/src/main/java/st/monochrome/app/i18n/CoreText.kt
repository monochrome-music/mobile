package st.monochrome.app.i18n

import android.content.Context
import android.content.res.Resources
import androidx.appcompat.app.AppCompatDelegate
import st.monochrome.app.R
import st.monochrome.core.CoreMessage
import st.monochrome.core.ItemRef
import st.monochrome.core.Mix
import st.monochrome.core.coreMessage
import st.monochrome.core.savedMixSeed

fun coreText(text: String): UiText = when (val m = runCatching { coreMessage(text) }.getOrNull()) {
    null -> UiText.Raw(text)
    is CoreMessage.SessionExpired -> UiText.Res(R.string.core_session_expired)
    is CoreMessage.SignInFailed -> UiText.Res(R.string.core_sign_in_failed, m.reason)
    is CoreMessage.AccountLoadFailed -> UiText.Res(R.string.core_account_load_failed)
    is CoreMessage.VerifyEmail -> UiText.Res(R.string.core_verify_email)
    is CoreMessage.SignInStartFailed -> UiText.Res(R.string.core_sign_in_start_failed)
    is CoreMessage.InvalidCredentials -> UiText.Res(R.string.core_invalid_credentials)
    is CoreMessage.TooManyAttempts -> UiText.Res(R.string.core_too_many_attempts)
    is CoreMessage.SomethingWentWrong -> UiText.Res(R.string.core_something_went_wrong, m.code.toString())
    is CoreMessage.MalformedResponse -> UiText.Res(R.string.core_malformed_response)
    is CoreMessage.MalformedTrack -> UiText.Res(R.string.core_malformed_track)
    is CoreMessage.MalformedAlbum -> UiText.Res(R.string.core_malformed_album)
    is CoreMessage.MalformedArtist -> UiText.Res(R.string.core_malformed_artist)
    is CoreMessage.RequestTimedOut -> UiText.Res(R.string.core_request_timed_out)
    is CoreMessage.ConnectionFailed -> UiText.Res(R.string.core_connection_failed)
    is CoreMessage.RequestFailed -> UiText.Res(R.string.core_request_failed)
    is CoreMessage.RequestFailedCode -> UiText.Res(R.string.core_request_failed_code, m.code.toString())
    is CoreMessage.SessionRequestFailed -> UiText.Res(R.string.core_session_request_failed, m.code.toString())
    is CoreMessage.ServerBusy -> UiText.Res(R.string.core_server_busy)
    is CoreMessage.EmptyResponse -> UiText.Res(R.string.core_empty_response)
    is CoreMessage.SyncUnreachable -> UiText.Res(R.string.core_sync_unreachable)
    is CoreMessage.TrackNotFound -> UiText.Res(R.string.core_track_not_found)
    is CoreMessage.MixNoTracks -> UiText.Res(R.string.core_mix_no_tracks)
    is CoreMessage.MixUnavailable -> UiText.Res(R.string.core_mix_unavailable)
    is CoreMessage.NoStream -> UiText.Res(R.string.core_no_stream, m.code.toString())
    is CoreMessage.DownloadRestarted -> UiText.Res(R.string.core_download_restarted)
    is CoreMessage.DownloadInterrupted -> UiText.Res(R.string.core_download_interrupted)
    is CoreMessage.DownloadFailed -> UiText.Res(R.string.core_download_failed, m.code.toString())
    is CoreMessage.DownloadUnsupported -> UiText.Res(R.string.core_download_unsupported)
    is CoreMessage.UsernameEmpty -> UiText.Res(R.string.core_username_empty)
    is CoreMessage.LibraryImportFailed -> UiText.Res(R.string.core_library_import_failed)
    is CoreMessage.SettingsImportFailed -> UiText.Res(R.string.core_settings_import_failed)
    is CoreMessage.PlaylistParseFailed -> UiText.Res(R.string.core_playlist_parse_failed, m.format, m.detail)
    is CoreMessage.PlaylistNoTracks -> UiText.Res(R.string.core_playlist_no_tracks, m.format)
    is CoreMessage.EqDataFetchFailed -> UiText.Res(R.string.core_eq_data_fetch_failed, m.name)
    is CoreMessage.InvalidTargetCurve -> UiText.Res(R.string.core_invalid_target_curve)
    is CoreMessage.ScrobbleAuthIncomplete -> UiText.Res(R.string.core_scrobble_auth_incomplete)
    is CoreMessage.InvalidListenBrainzToken -> UiText.Res(R.string.core_invalid_listenbrainz_token)
    is CoreMessage.SharedSignIn -> UiText.Res(R.string.core_shared_sign_in)
    is CoreMessage.SharedOwnerOnly -> UiText.Res(R.string.core_shared_owner_only)
    is CoreMessage.SharedOffline -> UiText.Res(R.string.core_shared_offline)
    is CoreMessage.LinkInvalid -> UiText.Res(R.string.core_link_invalid)
    is CoreMessage.LinkNotFound -> UiText.Res(R.string.core_link_not_found)
    is CoreMessage.LinkBusy -> UiText.Res(R.string.core_link_busy)
    is CoreMessage.LinkFailed -> UiText.Res(R.string.core_link_failed)
    is CoreMessage.LinkEmpty -> UiText.Res(R.string.core_link_empty)
}

fun Resources.coreString(text: String): String = coreText(text).resolve(this)

fun Context.coreString(text: String): String = coreText(text).resolve(this)

fun Throwable.coreMessageOrNull(context: Context): String? = message?.let { context.coreString(it) }

object AppText {
    private lateinit var app: Context
    private var cached: Pair<String, Resources>? = null

    fun init(context: Context) {
        app = context.applicationContext
    }

    val resources: Resources
        @Synchronized get() {
            val tags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
            cached?.takeIf { it.first == tags }?.let { return it.second }
            return app.localized().resources.also { cached = tags to it }
        }

    fun string(id: Int, vararg args: Any): String = resources.getString(id, *args)
}

fun Resources.mixTitle(mix: Mix): String =
    mix.seed?.let { getString(R.string.mix_title_seeded, it) } ?: savedMixTitle(mix.id, mix.title)

fun Resources.savedMixTitle(id: String, title: String): String =
    savedMixSeed(id, title)?.let { getString(R.string.mix_title_seeded, it) }
        ?: if (title == CORE_MIX_FALLBACK) getString(R.string.mix_fallback_name) else title

fun Resources.mixSubtitle(mix: Mix): String {
    if (mix.summaryArtists.isEmpty()) return savedMixSubtitle(mix.subtitle)
    val names = mix.summaryArtists.joinToString(getString(R.string.common_list_separator))
    return if (mix.summaryMore) getString(R.string.mix_summary_more, names) else names
}

fun Resources.savedMixSubtitle(subtitle: String): String {
    if (subtitle == CORE_MIX_FALLBACK) return getString(R.string.mix_fallback_name)
    val names = subtitle.removeSuffix(CORE_MORE_SUFFIX)
    val joined = names.split(CORE_SEPARATOR).joinToString(getString(R.string.common_list_separator))
    return if (names.length < subtitle.length) getString(R.string.mix_summary_more, joined) else joined
}

fun Resources.savedPlaylistSubtitle(ref: ItemRef): String = listOfNotNull(
    getString(R.string.library_saved_playlist_kind),
    ref.owner?.let { getString(R.string.library_saved_playlist_by, it) },
    ref.count.takeIf { it > 0 }?.let { getQuantityString(R.plurals.common_song_count, it, it) },
).joinToString(" · ")

private const val CORE_MIX_FALLBACK = "Mix"
private const val CORE_MORE_SUFFIX = " and more"
private const val CORE_SEPARATOR = ", "
