package com.herocamera.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Memory-safe bitmap helpers. The Galaxy M13 has 4 GB RAM and a 50 MP sensor: a single full-res
 * ARGB bitmap is ~200 MB. Everything AI-related therefore works on downscaled copies
 * (≤2048 px on the long edge, enhancement capped at 4096 px) and recycles aggressively.
 * Unprocessed direct captures keep full sensor resolution because they never decode to a Bitmap.
 */
object BitmapUtils {

    fun longEdge(bitmap: Bitmap): Int = max(bitmap.width, bitmap.height)

    fun scaleToMaxDimension(source: Bitmap, maxDimension: Int): Bitmap {
        val longest = longEdge(source)
        if (maxDimension <= 0 || longest <= maxDimension) return source
        val scale = maxDimension.toFloat() / longest.toFloat()
        val w = (source.width * scale).toInt().coerceAtLeast(1)
        val h = (source.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, w, h, true)
    }

    fun scaledCopy(source: Bitmap, maxDimension: Int, recycleSource: Boolean = false): Bitmap {
        val out = scaleToMaxDimension(source, maxDimension)
        val result = if (out === source) source.copy(source.config ?: Bitmap.Config.ARGB_8888, true) else out
        if (recycleSource && result !== source) source.recycle()
        return result
    }

    fun rotate(bitmap: Bitmap, degrees: Float, flipHorizontal: Boolean = false, recycleSource: Boolean = false): Bitmap {
        if (degrees == 0f && !flipHorizontal) return bitmap
        val matrix = Matrix()
        if (flipHorizontal) matrix.postScale(-1f, 1f)
        if (degrees != 0f) matrix.postRotate(degrees)
        val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (recycleSource && out !== bitmap) bitmap.recycle()
        return out
    }

    private fun sampleSizeFor(width: Int, height: Int, maxDimension: Int): Int {
        if (maxDimension <= 0) return 1
        var sample = 1
        var w = width; var h = height
        while (max(w, h) / 2 >= maxDimension) { w /= 2; h /= 2; sample *= 2 }
        return sample
    }

    fun decodeDownscaledFromBytes(bytes: ByteArray, maxDimension: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDimension)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val rotation = try {
            when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                ExifInterface.ORIENTATION_TRANSPOSE -> 90f
                ExifInterface.ORIENTATION_TRANSVERSE -> 270f
                else -> 0f
            }
        } catch (e: Exception) { 0f }
        return if (rotation != 0f) rotate(decoded, rotation, recycleSource = true) else decoded
    }

    fun decodeDownscaledFromUri(context: Context, uri: Uri, maxDimension: Int): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDimension)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val rotation = try {
            resolver.openInputStream(uri)?.use { stream ->
                when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (e: Exception) { 0f }
        return if (rotation != 0f) rotate(decoded, rotation, recycleSource = true) else decoded
    }

    fun grayscaleCopy(source: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val paint = android.graphics.Paint()
        paint.colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) })
        canvas.drawBitmap(source, 0f, 0f, paint)
        return out
    }

    /** Separable box blur. Intended for ≤ ~2 MP bitmaps; radius is clamped for safety on the M13. */
    fun boxBlur(source: Bitmap, radius: Int): Bitmap {
        val r = radius.coerceIn(1, 24)
        if (source.width < 2 || source.height < 2) return source
        val w = source.width; val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        horizontalPass(pixels, tmp, w, h, r)
        verticalPass(tmp, pixels, w, h, r)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun clampIndex(i: Int, max: Int) = i.coerceIn(0, max)

    private fun horizontalPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val window = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var sr = 0; var sg = 0; var sb = 0; var sa = 0
            for (dx in -r..r) {
                val p = src[row + clampIndex(dx, w - 1)]
                sa += android.graphics.Color.alpha(p); sr += android.graphics.Color.red(p)
                sg += android.graphics.Color.green(p); sb += android.graphics.Color.blue(p)
            }
            for (x in 0 until w) {
                val o = row + x
                dst[o] = android.graphics.Color.argb(sa / window, sr / window, sg / window, sb / window)
                val pAdd = src[row + clampIndex(x + r + 1, w - 1)]
                val pSub = src[row + clampIndex(x - r, w - 1)]
                sa += android.graphics.Color.alpha(pAdd) - android.graphics.Color.alpha(pSub)
                sr += android.graphics.Color.red(pAdd) - android.graphics.Color.red(pSub)
                sg += android.graphics.Color.green(pAdd) - android.graphics.Color.green(pSub)
                sb += android.graphics.Color.blue(pAdd) - android.graphics.Color.blue(pSub)
            }
        }
    }

    private fun verticalPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val window = 2 * r + 1
        val xRange = 0 until w
        for (x in xRange) {
            var sr = 0; var sg = 0; var sb = 0; var sa = 0
            for (dy in -r..r) {
                val p = src[clampIndex(dy, h - 1) * w + x]
                sa += android.graphics.Color.alpha(p); sr += android.graphics.Color.red(p)
                sg += android.graphics.Color.green(p); sb += android.graphics.Color.blue(p)
            }
            for (y in 0 until h) {
                val o = y * w + x
                dst[o] = android.graphics.Color.argb(sa / window, sr / window, sg / window, sb / window)
                val pAdd = src[clampIndex(y + r + 1, h - 1) * w + x]
                val pSub = src[clampIndex(y - r, h - 1) * w + x]
                sa += android.graphics.Color.alpha(pAdd) - android.graphics.Color.alpha(pSub)
                sr += android.graphics.Color.red(pAdd) - android.graphics.Color.red(pSub)
                sg += android.graphics.Color.green(pAdd) - android.graphics.Color.green(pSub)
                sb += android.graphics.Color.blue(pAdd) - android.graphics.Color.blue(pSub)
            }
        }
    }

    /** Cheap gaussian-ish blur: aggressively downscale, box-blur the small copy, upscale back. */
    fun blurredCopy(source: Bitmap, strength: Float): Bitmap {
        val smallWidth = max(16, (source.width / 6).coerceAtMost(160))
        val smallHeight = max(16, (source.height * smallWidth / max(1, source.width)).coerceAtMost(160))
        val small = Bitmap.createScaledBitmap(source, smallWidth, smallHeight, true)
        val radius = (2 + strength * 8).toInt().coerceIn(2, 10)
        val blurredSmall = boxBlur(small, radius)
        if (blurredSmall !== small) small.recycle()
        val full = Bitmap.createScaledBitmap(blurredSmall, source.width, source.height, true)
        if (full !== blurredSmall) blurredSmall.recycle()
        return full
    }

    /** White-on-transparent Sobel edge map — the Ghost "Edge outline" blend mode. */
    fun edgeOutlineBitmap(source: Bitmap): Bitmap {
        val work = scaleToMaxDimension(source, 640)
        val w = work.width; val h = work.height
        val gray = grayscaleCopy(work)
        val pixels = IntArray(w * h)
        gray.getPixels(pixels, 0, w, 0, 0, w, h)
        if (work !== source) work.recycle()
        gray.recycle()
        val grayVals = FloatArray(w * h) { (android.graphics.Color.red(pixels[it]) + android.graphics.Color.green(pixels[it]) + android.graphics.Color.blue(pixels[it])) / 765f }
        val outPixels = IntArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val gx = -grayVals[i - w - 1] - 2f * grayVals[i - 1] - grayVals[i + w - 1] +
                    grayVals[i - w + 1] + 2f * grayVals[i + 1] + grayVals[i + w + 1]
                val gy = -grayVals[i - w - 1] - 2f * grayVals[i - w] - grayVals[i - w + 1] +
                    grayVals[i + w - 1] + 2f * grayVals[i + w] + grayVals[i + w + 1]
                val mag = (abs(gx) + abs(gy)).coerceIn(0f, 1f)
                val alpha = (mag * 255f * 1.6f).toInt().coerceIn(0, 255)
                outPixels[i] = android.graphics.Color.argb(alpha, 255, 255, 0)
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(outPixels, 0, w, 0, 0, w, h)
        return out
    }

    fun recycleQuietly(bitmap: Bitmap?) {
        try { bitmap?.recycle() } catch (_: Exception) { }
    }
}
