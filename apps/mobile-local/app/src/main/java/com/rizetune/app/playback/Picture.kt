package com.rizetune.app.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.rizetune.app.data.Online

private const val FLAG = "v"
/** The same song from the internet, now with its picture, up to [lines] sharp. */
fun withPicture(uri: String, lines: Int): String = Uri.parse(uri).buildUpon().appendQueryParameter(FLAG, "$lines").build().toString()
/** How sharp the picture that comes with this queue entry may be; null = only sound. */
fun pictureLines(uri: Uri?): Int? = if (uri?.scheme == Online.SCHEME) uri.getQueryParameter(FLAG)?.toIntOrNull() else null
fun hasPicture(uri: Uri?) = pictureLines(uri) != null

/** The sound as always, plus the picture of the same video when the queue entry asks for it: two addresses, one song. */
@OptIn(UnstableApi::class)
class PictureSources(private val base: DefaultMediaSourceFactory) : MediaSource.Factory {
    override fun setDrmSessionManagerProvider(p: DrmSessionManagerProvider): MediaSource.Factory = apply { base.setDrmSessionManagerProvider(p) }
    override fun setLoadErrorHandlingPolicy(p: LoadErrorHandlingPolicy): MediaSource.Factory = apply { base.setLoadErrorHandlingPolicy(p) }
    override fun getSupportedTypes(): IntArray = base.supportedTypes
    override fun createMediaSource(item: MediaItem): MediaSource {
        val uri = item.localConfiguration?.uri
        if (uri?.scheme == Online.SCHEME && uri.authority == Online.OFFICIAL)
            return androidx.media3.exoplayer.source.SilenceMediaSource.Factory().setDurationUs(10_000_000).createMediaSource().also { it.updateMediaItem(item) }
        if (uri == null || !hasPicture(uri)) return base.createMediaSource(item)
        val picture = item.buildUpon().setUri(uri.buildUpon().authority(Online.PICTURE).build()).build()
        return MergingMediaSource(true, base.createMediaSource(item), base.createMediaSource(picture))   // the first one names the queue entry
    }
}
