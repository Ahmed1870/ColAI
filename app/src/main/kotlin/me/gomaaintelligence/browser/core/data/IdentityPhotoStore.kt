package me.gomaaintelligence.browser.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import java.io.File

/**
 * Gallery photos for identities.
 *
 * The picker is the system photo picker (PickVisualMedia) — no storage
 * permission. The chosen image is copied into app-private storage,
 * downscaled to [MAX_DIMENSION] and re-encoded as JPEG, which strips EXIF
 * (including location) instead of carrying the original file around.
 * Only the relative file name is stored on the Session row.
 */
object IdentityPhotoStore {

    private const val TAG = "IdentityPhotoStore"
    const val DIRECTORY_NAME = "identity_photos"
    const val MAX_DIMENSION = 512

    /** File name for an identity photo; session ids are UUIDs, sanitised anyway. */
    fun photoFileName(sessionId: String): String {
        val safe = sessionId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        require(safe.isNotEmpty()) { "session id has no safe characters" }
        return "$safe.jpg"
    }

    fun photoFile(context: Context, fileName: String): File =
        File(File(context.filesDir, DIRECTORY_NAME), File(fileName).name)

    /**
     * Copy [uri] into private storage for [sessionId].
     * Returns the stored file name, or null when the image cannot be read.
     */
    fun importPhoto(context: Context, sessionId: String, uri: Uri): String? {
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                Log.w(TAG, "Picked image has no decodable bounds")
                return null
            }
            val (targetW, targetH) = scaledDimensions(bounds.outWidth, bounds.outHeight)
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, targetW, targetH)
            }
            val decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            } ?: return null
            val scaled = if (decoded.width == targetW && decoded.height == targetH) {
                decoded
            } else {
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
            }
            val fileName = photoFileName(sessionId)
            val target = photoFile(context, fileName)
            target.parentFile?.mkdirs()
            target.outputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
            fileName
        } catch (e: Exception) {
            Log.e(TAG, "Importing identity photo failed", e)
            null
        }
    }

    fun deletePhoto(context: Context, fileName: String?) {
        if (fileName.isNullOrBlank()) return
        try {
            photoFile(context, fileName).delete()
        } catch (e: Exception) {
            Log.w(TAG, "Deleting identity photo failed", e)
        }
    }

    /** Dimensions after capping the longest side at [MAX_DIMENSION]. */
    fun scaledDimensions(width: Int, height: Int, maxDimension: Int = MAX_DIMENSION): Pair<Int, Int> {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        val longest = maxOf(width, height)
        if (longest <= maxDimension) return width to height
        val scale = maxDimension.toFloat() / longest
        return maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
    }

    private fun sampleSize(width: Int, height: Int, targetW: Int, targetH: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= targetW && height / (sample * 2) >= targetH) {
            sample *= 2
        }
        return sample
    }
}
