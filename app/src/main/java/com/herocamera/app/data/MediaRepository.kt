package com.herocamera.app.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Scoped-storage media handling. Captures go to `DCIM/HeroCamera` via MediaStore — no legacy
 * storage permission is needed on Android 10+ (Galaxy M13 ships Android 12). The Photo Picker
 * (`PickVisualMedia`) is used for ghost/edit imports, so no READ_MEDIA_* permission is requested.
 */
class MediaRepository(private val context: Context) {

    private val resolver get() = context.contentResolver

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    fun createPendingPhotoUri(displayName: String? = null): Uri? {
        val displayName = displayName ?: "IMG_${timestamp()}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/HeroCamera")
                put("is_pending", 1)
            }
            // Pre-Q fallback (API 26-28) is covered by manifest WRITE_EXTERNAL_STORAGE maxSdk=28
            // and by DATA column below; M13 (API 31+) always takes the RELATIVE_PATH branch.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                val dir = File(context.getExternalFilesDir(null), "DCIM/HeroCamera").apply { mkdirs() }
                put(MediaStore.Images.Media.DATA, File(dir, displayName).absolutePath)
            }
        }
        return try {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            null
        }
    }

    fun finishPending(uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply { put("is_pending", 0) }
            try { resolver.update(uri, values, null, null) } catch (_: Exception) { }
        }
    }

    fun delete(uri: Uri): Boolean = try { resolver.delete(uri, null, null) > 0 } catch (e: Exception) { false }

    fun saveBitmapToMediaStore(bitmap: Bitmap, displayName: String? = null, quality: Int = 92): Uri? {
        val uri = createPendingPhotoUri(displayName) ?: return null
        return try {
            val ok = resolver.openOutputStream(uri, "wt")?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            } ?: false
            if (ok) { finishPending(uri); uri } else { delete(uri); null }
        } catch (e: Exception) {
            delete(uri); null
        }
    }

    fun saveBytes(data: ByteArray, displayName: String? = null): Uri? {
        val uri = createPendingPhotoUri(displayName) ?: return null
        return try {
            val ok = resolver.openOutputStream(uri, "wt")?.use { out -> out.write(data); true } ?: false
            if (ok) { finishPending(uri); uri } else { delete(uri); null }
        } catch (e: Exception) { delete(uri); null }
    }

    fun saveBitmapToFile(bitmap: Bitmap, file: File, quality: Int = 92): Boolean = try {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
    } catch (e: Exception) { false }

    fun overwriteBitmap(uri: Uri, bitmap: Bitmap, quality: Int = 92): Boolean = try {
        resolver.openOutputStream(uri, "wt")?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) } ?: false
    } catch (e: Exception) { false }

    fun queryLatestHeroCameraPhotoUri(): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null // RELATIVE_PATH is API 29+
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        return try {
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
                arrayOf("%HeroCamera%"),
                sortOrder
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                } else null
            }
        } catch (e: Exception) { null }
    }

    /**
     * Thumbnail for the bottom-left gallery button. Uses ContentResolver.loadThumbnail on API 29+
     * which is safe for media owned by this app; older devices fall back to a sampled decode.
     */
    fun loadThumbnail(uri: Uri, maxDimension: Int = 240): Bitmap? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val size = android.util.Size(maxDimension, maxDimension)
                resolver.loadThumbnail(uri, size, null)
            } catch (e: Exception) {
                com.herocamera.app.util.BitmapUtils.decodeDownscaledFromUri(context, uri, maxDimension)
            }
        } else {
            com.herocamera.app.util.BitmapUtils.decodeDownscaledFromUri(context, uri, maxDimension)
        }
    }
}
