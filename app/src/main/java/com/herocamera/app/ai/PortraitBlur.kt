package com.herocamera.app.ai

import android.graphics.Bitmap
import android.graphics.RectF
import com.herocamera.app.util.BitmapUtils

/**
 * Software bokeh for Portrait mode.
 *
 * Default engine: ML Kit face box (from [QualityChecker.detectFaces]) expanded into a soft
 * subject ellipse; everything outside is blended toward a heavily blurred copy with a feathered
 * falloff — robust and zero-model on the M13.
 *
 * Extension point: ML Kit Subject Segmentation / MediaPipe Selfie Segmentation can replace the
 * ellipse mask behind this same `apply` contract (feed a subject mask bitmap instead of a box)
 * on devices where those models are bundled. The interface is intentionally mask-ready:
 *
 *     fun applyWithMask(source, subjectMask, intensity) — blend where mask alpha is low.
 *
 * The ellipse fallback keeps Portrait mode useful even where segmentation is unavailable.
 */
object PortraitBlur {

    fun apply(source: Bitmap, intensity: Float, faceBox: RectF?): Bitmap {
        val amount = intensity.coerceIn(0f, 1f)
        val result = source.copy(Bitmap.Config.ARGB_8888, true)
        if (amount <= 0.01f) return result

        // Face box coordinates (if supplied) must already be in `source` pixel space.
        val cx: Float; val cy: Float; val rx: Float; val ry: Float
        if (faceBox != null && faceBox.width() > 0f && faceBox.height() > 0f) {
            cx = faceBox.centerX(); cy = faceBox.centerY()
            rx = faceBox.width() * 0.95f
            ry = faceBox.height() * 1.15f
        } else {
            // No face found: treat the centre of the frame as the subject (documented fallback).
            cx = source.width / 2f; cy = source.height * 0.42f
            rx = source.width * 0.34f; ry = source.height * 0.34f
        }

        val blurred = BitmapUtils.blurredCopy(source, 0.45f + amount * 0.55f)
        try {
            blendOutsideEllipse(result, blurred, cx, cy, rx.coerceAtLeast(1f), ry.coerceAtLeast(1f), amount)
        } finally {
            BitmapUtils.recycleQuietly(blurred)
        }
        return result
    }

    private fun blendOutsideEllipse(
        target: Bitmap, blurred: Bitmap, cx: Float, cy: Float, rx: Float, ry: Float, intensity: Float
    ) {
        val w = target.width; val h = target.height
        if (blurred.width != w || blurred.height != h) return
        val chunkRows = 256
        var y0 = 0
        while (y0 < h) {
            val rows = minOf(chunkRows, h - y0)
            val pixels = IntArray(w * rows)
            val blurPixels = IntArray(w * rows)
            target.getPixels(pixels, 0, w, 0, y0, w, rows)
            blurred.getPixels(blurPixels, 0, w, 0, y0, w, rows)
            for (row in 0 until rows) {
                val y = y0 + row
                val dy = (y - cy) / ry
                val dySq = dy * dy
                for (x in 0 until w) {
                    val dx = (x - cx) / rx
                    val q = dx * dx + dySq
                    // Feathered mask: sharp near the subject edge, full blur far away.
                    val outside = smoothstep(1.0f, 1.9f, q)
                    val amount = (outside * intensity * 0.95f).coerceIn(0f, 1f)
                    if (amount <= 0.001f) continue
                    val idx = row * w + x
                    val p = pixels[idx]; val bp = blurPixels[idx]
                    pixels[idx] = android.graphics.Color.argb(
                        android.graphics.Color.alpha(p),
                        (android.graphics.Color.red(p) + (android.graphics.Color.red(bp) - android.graphics.Color.red(p)) * amount).toInt(),
                        (android.graphics.Color.green(p) + (android.graphics.Color.green(bp) - android.graphics.Color.green(p)) * amount).toInt(),
                        (android.graphics.Color.blue(p) + (android.graphics.Color.blue(bp) - android.graphics.Color.blue(p)) * amount).toInt()
                    )
                }
            }
            target.setPixels(pixels, 0, w, 0, y0, w, rows)
            y0 += rows
        }
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
