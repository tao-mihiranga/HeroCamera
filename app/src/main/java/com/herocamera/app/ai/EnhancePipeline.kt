package com.herocamera.app.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Build
import com.herocamera.app.util.BitmapUtils
import kotlin.math.pow

/**
 * One-tap AI enhancement (all local, all background-thread):
 *  1. Per-channel percentile histogram stretch (2nd–98th) — opens crushed shadows and
 *     recovers highlights — with a mild gamma shadow lift folded into the LUT.
 *  2. Dark-area noise reduction: blend toward a blurred copy only where pixels are dark,
 *     where sensor noise lives and where the M13 struggles most.
 *  3. Gentle saturation/micro-contrast and an unsharp-style overlay (blurred copy in
 *     OVERLAY mode) for perceived sharpness without halos.
 *
 * Full-resolution work is capped at a 4096 px long edge and processed in row chunks to
 * bound peak memory on 4 GB devices. Preview work runs on a 1600 px copy.
 */
object EnhancePipeline {

    const val MAX_OUTPUT_DIMENSION = 4096
    const val PREVIEW_DIMENSION = 1600

    fun enhance(source: Bitmap, strength: Float = 0.75f): Bitmap {
        val s = strength.coerceIn(0f, 1f)
        val work = if (BitmapUtils.longEdge(source) > MAX_OUTPUT_DIMENSION) {
            BitmapUtils.scaleToMaxDimension(source, MAX_OUTPUT_DIMENSION)
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
        }

        applyHistogramStretchWithShadowLift(work, s)

        // Dark-area denoise + micro-sharpen helper image.
        val blurred = BitmapUtils.blurredCopy(work, 0.35f + s * 0.4f)
        blendDarkAreasToward(work, blurred, s)

        // Saturation / contrast nudge via hardware colour matrix.
        val saturationBoost = 1f + s * 0.16f
        val contrastBoost = 1f + s * 0.07f
        val matrix = ColorMatrix().apply { setSaturation(saturationBoost) }
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                contrastBoost, 0f, 0f, 0f, (1f - contrastBoost) * 127.5f,
                0f, contrastBoost, 0f, 0f, (1f - contrastBoost) * 127.5f,
                0f, 0f, contrastBoost, 0f, (1f - contrastBoost) * 127.5f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        matrix.postConcat(contrastMatrix)
        val graded = Bitmap.createBitmap(work.width, work.height, Bitmap.Config.ARGB_8888)
        Canvas(graded).drawBitmap(work, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) })
        work.recycle()
        var result = graded

        // Unsharp-style overlay: low-alpha blurred copy in OVERLAY mode (API 29+), else SRC_OVER.
        if (s > 0.05f) {
            val overlay = Bitmap.createBitmap(result.width, result.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(overlay)
            canvas.drawBitmap(result, 0f, 0f, Paint())
            val paint = Paint().apply {
                alpha = (s * 80).toInt().coerceIn(0, 110)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
                }
            }
            canvas.drawBitmap(blurred, 0f, 0f, paint)
            result.recycle()
            result = overlay
        }
        BitmapUtils.recycleQuietly(blurred)
        return result
    }

    private fun applyHistogramStretchWithShadowLift(bitmap: Bitmap, strength: Float) {
        val analysis = BitmapUtils.scaleToMaxDimension(bitmap, 512)
        val w = analysis.width; val h = analysis.height
        val pixels = IntArray(w * h)
        analysis.getPixels(pixels, 0, w, 0, 0, w, h)
        val reds = IntArray(pixels.size); val greens = IntArray(pixels.size); val blues = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            reds[i] = android.graphics.Color.red(p)
            greens[i] = android.graphics.Color.green(p)
            blues[i] = android.graphics.Color.blue(p)
        }
        if (analysis !== bitmap) analysis.recycle()

        fun percentile(sorted: IntArray, fraction: Float): Int {
            if (sorted.isEmpty()) return 0
            val idx = (fraction * (sorted.size - 1)).toInt().coerceIn(0, sorted.size - 1)
            return sorted[idx]
        }
        reds.sort(); greens.sort(); blues.sort()
        val gamma = 1f - strength * 0.22f // <1 lifts shadows
        fun buildLut(sorted: IntArray): IntArray {
            val lo = percentile(sorted, 0.02f).toFloat()
            val hi = percentile(sorted, 0.98f).toFloat().coerceAtLeast(lo + 1f)
            return IntArray(256) { v ->
                var x = (v / 255f).pow(gamma)
                x = (x - lo / 255f) / ((hi - lo) / 255f)
                (x.coerceIn(0f, 1f) * 255f).toInt()
            }
        }
        val lutR = buildLut(reds); val lutG = buildLut(greens); val lutB = buildLut(blues)
        applyLutsInChunks(bitmap, lutR, lutG, lutB)
    }

    private fun applyLutsInChunks(bitmap: Bitmap, lutR: IntArray, lutG: IntArray, lutB: IntArray) {
        val w = bitmap.width; val h = bitmap.height
        val chunkRows = 256
        var y0 = 0
        while (y0 < h) {
            val rows = minOf(chunkRows, h - y0)
            val pixels = IntArray(w * rows)
            bitmap.getPixels(pixels, 0, w, 0, y0, w, rows)
            for (i in pixels.indices) {
                val p = pixels[i]
                pixels[i] = android.graphics.Color.argb(
                    android.graphics.Color.alpha(p),
                    lutR[android.graphics.Color.red(p)],
                    lutG[android.graphics.Color.green(p)],
                    lutB[android.graphics.Color.blue(p)]
                )
            }
            bitmap.setPixels(pixels, 0, w, 0, y0, w, rows)
            y0 += rows
        }
    }

    private fun blendDarkAreasToward(bitmap: Bitmap, blurred: Bitmap, strength: Float) {
        if (blurred.width != bitmap.width || blurred.height != bitmap.height) return
        val w = bitmap.width; val h = bitmap.height
        val chunkRows = 256
        var y0 = 0
        while (y0 < h) {
            val rows = minOf(chunkRows, h - y0)
            val pixels = IntArray(w * rows)
            val blurPixels = IntArray(w * rows)
            bitmap.getPixels(pixels, 0, w, 0, y0, w, rows)
            blurred.getPixels(blurPixels, 0, w, 0, y0, w, rows)
            for (i in pixels.indices) {
                val p = pixels[i]
                val lum = (0.299f * android.graphics.Color.red(p) +
                    0.587f * android.graphics.Color.green(p) +
                    0.114f * android.graphics.Color.blue(p)) / 255f
                if (lum < 0.38f) {
                    val darkFactor = (0.38f - lum) / 0.38f
                    val amount = (darkFactor * strength * 0.45f).coerceIn(0f, 0.5f)
                    val bp = blurPixels[i]
                    pixels[i] = android.graphics.Color.argb(
                        android.graphics.Color.alpha(p),
                        (android.graphics.Color.red(p) + (android.graphics.Color.red(bp) - android.graphics.Color.red(p)) * amount).toInt(),
                        (android.graphics.Color.green(p) + (android.graphics.Color.green(bp) - android.graphics.Color.green(p)) * amount).toInt(),
                        (android.graphics.Color.blue(p) + (android.graphics.Color.blue(bp) - android.graphics.Color.blue(p)) * amount).toInt()
                    )
                }
            }
            bitmap.setPixels(pixels, 0, w, 0, y0, w, rows)
            y0 += rows
        }
    }

    /** Mild exposure lift used by Night fallback when only a single frame was captured. */
    fun brighten(source: Bitmap, stops: Float): Bitmap {
        val out = source.copy(Bitmap.Config.ARGB_8888, true)
        val factor = Math.pow(2.0, stops.toDouble()).toFloat()
        val lut = IntArray(256) { (it * factor).toInt().coerceIn(0, 255) }
        applyLutsInChunks(out, lut, lut, lut)
        return out
    }
}
