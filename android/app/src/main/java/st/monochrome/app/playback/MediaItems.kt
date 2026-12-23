package st.monochrome.app.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants
import st.monochrome.app.data.StreamQuality
import st.monochrome.app.data.Track
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.cover
import st.monochrome.app.data.isPodcast
import st.monochrome.app.data.param
import st.monochrome.core.decodeTrack
import st.monochrome.core.encodeTrack

private const val KEY_TRACK = "mono.track"
private const val KEY_SOURCE = "mono.source"
private const val KEY_FROM = "mono.from"
private const val KEY_UID = "mono.uid"

enum class QueueSource { Context, Queue, Auto }

const val SCHEME = "mono"

fun Track.toMediaItem(quality: StreamQuality, source: QueueSource = QueueSource.Context, from: String? = null): MediaItem {
    val extras = Bundle().apply {
        putString(KEY_TRACK, encodeTrack(this@toMediaItem))
        putString(KEY_SOURCE, source.name)
        from?.let { putString(KEY_FROM, it) }
        putString(KEY_UID, java.util.UUID.randomUUID().toString())
        if (explicit) putLong(MediaConstants.EXTRAS_KEY_IS_EXPLICIT, MediaConstants.EXTRAS_VALUE_ATTRIBUTE_PRESENT)
    }
    val metadata = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artistLine)
        .setAlbumTitle(albumTitle)
        .setArtworkUri(cover?.let(Uri::parse))
        .setDurationMs(durationMs.takeIf { it > 0 })
        .setTrackNumber(trackNumber)
        .setIsPlayable(true)
        .setIsBrowsable(false)
        .setMediaType(if (isPodcast) MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE else MediaMetadata.MEDIA_TYPE_MUSIC)
        .setExtras(extras)
        .build()
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(Uri.Builder().scheme(SCHEME).authority("track").appendPath(id).appendQueryParameter("q", quality.param).build())
        .setMediaMetadata(metadata)
        .build()
}

fun MediaItem.withQuality(quality: StreamQuality): MediaItem =
    if (localConfiguration?.uri?.getQueryParameter("q") == quality.param) this
    else buildUpon().setUri(Uri.Builder().scheme(SCHEME).authority("track").appendPath(mediaId).appendQueryParameter("q", quality.param).build()).build()

val MediaItem.quality: String?
    get() = localConfiguration?.uri?.getQueryParameter("q")

val MediaItem.encodedTrack: String?
    get() = mediaMetadata.extras?.getString(KEY_TRACK)

fun MediaItem.reopened(): MediaItem {
    val uri = localConfiguration?.uri ?: return this
    return buildUpon().setUri(
        Uri.Builder().scheme(SCHEME).authority("track").appendPath(mediaId)
            .appendQueryParameter("q", uri.getQueryParameter("q") ?: "lossless")
            .appendQueryParameter("n", java.util.UUID.randomUUID().toString()).build(),
    ).build()
}

val MediaItem.track: Track?
    get() = encodedTrack?.let(::decodeTrack)

val MediaItem.source: QueueSource
    get() = mediaMetadata.extras?.getString(KEY_SOURCE)?.let { runCatching { QueueSource.valueOf(it) }.getOrNull() } ?: QueueSource.Context

val MediaItem.from: String?
    get() = mediaMetadata.extras?.getString(KEY_FROM)

val MediaItem.uid: String
    get() = mediaMetadata.extras?.getString(KEY_UID) ?: mediaId
