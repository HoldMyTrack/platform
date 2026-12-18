package dev.holdmytrack.android.web

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream

/**
 * A picked avatar made small before Settings' page uploads it: a phone photo is often past the
 * server's 5 MB limit, or in a format it won't take (HEIC), and an avatar is never shown larger
 * than a few hundred pixels — so it's decoded at a reduced size and scaled to at most [MAX_PX] on
 * its long side. It goes as PNG when any pixel is see-through, since JPEG has no alpha and would
 * store the cut-out as black, and as JPEG otherwise (#999). Run off the main thread.
 */
object AvatarImage {

    private const val MAX_PX = 512

    /** A shrunk avatar: its bytes and the file name that tells the page its type. */
    class Shrunk(val bytes: ByteArray, val name: String)

    /** The image at [uri] made small, or null when it can't be decoded. */
    fun shrink(context: Context, uri: Uri): Shrunk? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_PX) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val scale = MAX_PX.toFloat() / maxOf(decoded.width, decoded.height)
        val sized = if (scale < 1f) decoded.scale((decoded.width * scale).toInt(), (decoded.height * scale).toInt()) else decoded
        // hasAlpha is only the config's promise; an opaque PNG makes it too.
        val png = sized.hasAlpha() && IntArray(sized.width * sized.height)
            .also { sized.getPixels(it, 0, sized.width, 0, 0, sized.width, sized.height) }
            .let(::seeThrough)
        return ByteArrayOutputStream().use { out ->
            sized.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, out)
            Shrunk(out.toByteArray(), fileName(png))
        }
    }

    /** Whether any of [pixels], as ARGB colour ints, is less than fully opaque. */
    fun seeThrough(pixels: IntArray): Boolean = pixels.any { it ushr 24 != 0xFF }

    /** The upload's file name for its format. */
    fun fileName(png: Boolean): String = if (png) "avatar.png" else "avatar.jpg"
}
