package com.rizetune.app.data

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import coil3.ImageLoader
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.size.pxOrElse
import java.io.IOException

/**
 * YouTube's "no thumbnail" picture (a grey box with three dots), which downloaders save inside the file as its cover.
 * [lum] gives the grey level at a point of the picture's central square (0..1), or -1 where it has colour.
 */
fun isEmptyThumb(lum: (Float, Float) -> Int): Boolean {
    fun near(x: Float, y: Float, v: Int, by: Int = 12) = kotlin.math.abs(lum(x, y) - v) <= by
    val border = listOf(0.02f, 0.25f, 0.5f, 0.75f, 0.98f).all { near(it, 0.02f, 204) && near(it, 0.98f, 204) && near(0.02f, it, 204) && near(0.98f, it, 204) }
    return border && listOf(0.27f, 0.4f, 0.5f, 0.6f, 0.73f).all { near(it, 0.4f, 134) && near(it, 0.6f, 134) } && near(0.5f, 0.5f, 204, 30)
}
private fun emptyThumb(b: Bitmap): Boolean {
    val src = if (Build.VERSION.SDK_INT >= 26 && b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
    val side = minOf(src.width, src.height); val x0 = (src.width - side) / 2; val y0 = (src.height - side) / 2
    return isEmptyThumb { x, y ->
        val c = src.getPixel(x0 + (x * (side - 1)).toInt(), y0 + (y * (side - 1)).toInt())
        val r = c shr 16 and 255; val g = c shr 8 and 255; val bl = c and 255
        if (maxOf(r, g, bl) - minOf(r, g, bl) > 12) -1 else (r + g + bl) / 3
    }
}

/**
 * Covers of the phone's songs ("rtart://art/12.40.41", from [Api.coverUrl]): the picture inside each file, tried in
 * order until one has a picture. Android's album art groups files by album name and folder, so songs with no
 * album tag all showed the same picture; reading the file's own picture avoids that. On Android 10+ the system
 * thumbnail also finds a cover.jpg / folder.jpg next to the file and is cached by the system.
 */
class TrackArtFetcher(private val ctx: Context, private val ids: List<Long>, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val px = maxOf(options.size.width.pxOrElse { 512 }, options.size.height.pxOrElse { 512 }).coerceIn(64, 1024)
        for (id in ids) {
            val bmp = runCatching { load(id, px) }.getOrNull() ?: continue
            if (runCatching { emptyThumb(bmp) }.getOrDefault(false)) continue
            return ImageFetchResult(bmp.asImage(), isSampled = true, dataSource = DataSource.DISK)
        }
        throw IOException("no picture") // the placeholder mark stays
    }

    private fun load(id: Long, px: Int): Bitmap? {
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        if (Build.VERSION.SDK_INT >= 29) return ctx.contentResolver.loadThumbnail(uri, Size(px, px), null)
        val bytes = MediaMetadataRetriever().run {
            try { setDataSource(ctx, uri); embeddedPicture } finally { release() }
        } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= px && bounds.outHeight / (sample * 2) >= px) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    class Factory(private val ctx: Context) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != "rtart") return null
            val ids = data.path?.trim('/')?.split('.')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.isNotEmpty() } ?: return null
            return TrackArtFetcher(ctx.applicationContext, ids, options)
        }
    }
}
