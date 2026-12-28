package com.herocamera.app.ai

import android.graphics.Bitmap
import com.herocamera.app.domain.FrameStats
import com.herocamera.app.domain.SceneDetection
import com.herocamera.app.domain.SceneType
import kotlin.math.abs

/**
 * Heuristic scene classification. Deliberately tiny and explainable (no model file to ship):
 * it consumes the analysis stream's colour/histogram statistics, and optionally a face flag
 * from ML Kit. On a flagship this can be swapped for a small TFLite classifier behind the
 * same [SceneDetection] contract; the tuning it produces (suggested exposure bias / style)
 * is deliberately subtle so a misclassification never ruins a shot.
 */
object SceneDetector {

    fun fromStats(stats: FrameStats, faceDetected: Boolean): SceneDetection {
        val lum = stats.meanLuminance
        return when {
            faceDetected -> SceneDetection(SceneType.PORTRAIT, 0.9f, 0f)
            stats.skinRatio > 0.16f -> SceneDetection(SceneType.PORTRAIT, 0.65f, 0.15f)
            lum < 0.20f -> SceneDetection(SceneType.NIGHT, 0.85f, 0.4f)
            stats.edgeDensity > 0.16f && stats.saturationApprox < 0.28f && lum > 0.55f && stats.skyRatio < 0.08f ->
                SceneDetection(SceneType.DOCUMENT, 0.7f, 0.1f)
            stats.skyRatio > 0.22f && lum > 0.35f ->
                SceneDetection(SceneType.SKY, 0.7f, -0.2f)
            stats.warmRatio > 0.30f && stats.saturationApprox > 0.32f && lum in 0.25f..0.75f ->
                SceneDetection(SceneType.FOOD, 0.65f, 0.1f)
            (stats.greenRatio > 0.18f || stats.skyRatio > 0.10f) && lum > 0.30f ->
                SceneDetection(SceneType.LANDSCAPE, 0.6f, -0.1f)
            lum < 0.32f -> SceneDetection(SceneType.NIGHT, 0.5f, 0.3f)
            else -> SceneDetection(SceneType.AUTO, 0.4f, 0f)
        }
    }

    fun fromBitmap(bitmap: Bitmap, faceDetected: Boolean): SceneDetection {
        val w = bitmap.width; val h = bitmap.height
        if (w <= 0 || h <= 0) return SceneDetection()
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var lumSum = 0.0; var satSum = 0.0
        var skin = 0; var sky = 0; var green = 0; var warm = 0; var count = 0
        val gray = FloatArray(w * h)
        var i = 0
        while (i < pixels.size) {
            val p = pixels[i]
            val r = android.graphics.Color.red(p) / 255f
            val g = android.graphics.Color.green(p) / 255f
            val b = android.graphics.Color.blue(p) / 255f
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            gray[i] = lum
            lumSum += lum.toDouble()
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
            if (mx > 0.01f) satSum += ((mx - mn) / mx).toDouble()
            if (r > 0.35f && g in 0.18f..0.72f && b < 0.6f && r > g && g > b && (r - b) > 0.08f) skin++
            if (b > r && b > g && lum > 0.32f) sky++
            if (g > r && g > b && lum > 0.12f) green++
            if (r > g && g > b && (r - b) > 0.18f) warm++
            count++
            i += 4
        }
        var strong = 0; var checked = 0
        var y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                val idx = y * w + x
                val gx = -gray[idx - w - 1] - 2f * gray[idx - 1] - gray[idx + w - 1] +
                    gray[idx - w + 1] + 2f * gray[idx + 1] + gray[idx + w + 1]
                val gy = -gray[idx - w - 1] - 2f * gray[idx - w] - gray[idx - w + 1] +
                    gray[idx + w - 1] + 2f * gray[idx + w] + gray[idx + w + 1]
                if (abs(gx) + abs(gy) > 0.55f) strong++
                checked++
                x += 2
            }
            y += 2
        }
        val n = count.coerceAtLeast(1).toFloat()
        val stats = FrameStats(
            meanLuminance = (lumSum / n).toFloat(),
            saturationApprox = (satSum / n).toFloat(),
            skinRatio = skin / n, skyRatio = sky / n, greenRatio = green / n, warmRatio = warm / n,
            edgeDensity = if (checked > 0) strong.toFloat() / checked else 0f
        )
        return fromStats(stats, faceDetected)
    }
}
