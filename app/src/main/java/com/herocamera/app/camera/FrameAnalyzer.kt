package com.herocamera.app.camera

import android.annotation.SuppressLint
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.herocamera.app.domain.FrameStats
import kotlin.math.abs

/**
 * Runs on the dedicated 640×480 ImageAnalysis stream — never on full-resolution frames.
 *
 * Every ~180 ms it computes (sampled, far below full frame cost):
 *  • a 32-bin luminance histogram → mean / shadow % / highlight % for AI light correction,
 *  • lightweight colour statistics (skin, sky, green, warm ratios) for scene detection,
 *  • a coarse Sobel edge density (document / landscape hint).
 *
 * The callback is invoked on the analysis thread; consumers publish into StateFlows.
 */
class FrameAnalyzer(
    private val onStats: (FrameStats) -> Unit
) : ImageAnalysis.Analyzer {

    private var lastEmitMs = 0L
    private var frameToggle = false

    @SuppressLint("UnsafeOptInUsageError")
    override fun analyze(image: ImageProxy) {
        try {
            val now = image.imageInfo.timestamp / 1_000_000L
            if (now - lastEmitMs < 180L) return
            lastEmitMs = now
            frameToggle = !frameToggle

            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]
            val width = image.width
            val height = image.height
            val yBuffer = yPlane.buffer
            val uBuffer = uPlane.buffer
            val vBuffer = vPlane.buffer
            val yRowStride = yPlane.rowStride
            val uRowStride = uPlane.rowStride
            val vRowStride = vPlane.rowStride
            val uPixelStride = uPlane.pixelStride.coerceAtLeast(1)
            val vPixelStride = vPlane.pixelStride.coerceAtLeast(1)

            val histogram = IntArray(32)
            var lumSum = 0.0
            var shadow = 0
            var highlight = 0
            var rSum = 0.0; var gSum = 0.0; var bSum = 0.0
            var saturationSum = 0.0
            var skin = 0; var sky = 0; var green = 0; var warm = 0

            // Coarse luminance grid for Sobel edge density (every 6th pixel).
            val gridW = (width / 6).coerceAtLeast(1)
            val gridH = (height / 6).coerceAtLeast(1)
            val grid = if (frameToggle) FloatArray(gridW * gridH) else null

            var y = 0
            while (y < height) {
                // Buffers are accessed by absolute position; reset per row via duplicate().
                val rowBase = y * yRowStride
                var x = 0
                while (x < width) {
                    val yPos = rowBase + x
                    if (yPos < yBuffer.limit()) {
                        val yVal = yBuffer.get(yPos).toInt() and 0xFF
                        val lum01 = yVal / 255f
                        histogram[(lum01 * 31f).toInt().coerceIn(0, 31)]++
                        lumSum += lum01.toDouble()
                        if (lum01 < 0.12f) shadow++
                        if (lum01 > 0.88f) highlight++

                        val chromaX = x / 2
                        val chromaY = y / 2
                        val uPos = chromaY * uRowStride + chromaX * uPixelStride
                        val vPos = chromaY * vRowStride + chromaX * vPixelStride
                        if (uPos < uBuffer.limit() && vPos < vBuffer.limit()) {
                            val uVal = (uBuffer.get(uPos).toInt() and 0xFF) - 128
                            val vVal = (vBuffer.get(vPos).toInt() and 0xFF) - 128
                            val yy = (yVal - 16) * 1.164f
                            val r = (yy + 1.596f * vVal).coerceIn(0f, 255f)
                            val g = (yy - 0.813f * vVal - 0.391f * uVal).coerceIn(0f, 255f)
                            val b = (yy + 2.018f * uVal).coerceIn(0f, 255f)
                            rSum += r.toDouble(); gSum += g.toDouble(); bSum += b.toDouble()
                            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
                            if (mx > 1f) saturationSum += ((mx - mn) / mx).toDouble()
                            val rn = r / 255f; val gn = g / 255f; val bn = b / 255f
                            if (rn > 0.35f && gn in 0.18f..0.72f && bn < 0.6f && rn > gn && gn > bn && (rn - bn) > 0.08f) skin++
                            if (bn > rn && bn > gn && lum01 > 0.32f) sky++
                            if (gn > rn && gn > bn && lum01 > 0.12f) green++
                            if (rn > gn && gn > bn && (rn - bn) > 0.18f) warm++
                        }
                        if (grid != null && x % 6 == 0 && y % 6 == 0) {
                            val gx = x / 6; val gy = y / 6
                            if (gx in 0 until gridW && gy in 0 until gridH) grid[gy * gridW + gx] = lum01
                        }
                    }
                    x += 4 // sample every 4th pixel horizontally
                }
                y += 4 // and every 4th row
            }

            if (samplesCount(histogram) == 0) return
            val total = histogram.sum().toDouble().coerceAtLeast(1.0)
            val meanLum = (lumSum / total).toFloat().coerceIn(0f, 1f)

            var edgeDensity = 0f
            if (grid != null && gridW > 2 && gridH > 2) {
                var strong = 0; var checked = 0
                for (yy2 in 1 until gridH - 1) {
                    for (xx2 in 1 until gridW - 1) {
                        val idx = yy2 * gridW + xx2
                        val gx2 = -grid[idx - gridW - 1] - 2f * grid[idx - 1] - grid[idx + gridW - 1] +
                            grid[idx - gridW + 1] + 2f * grid[idx + 1] + grid[idx + gridW + 1]
                        val gy2 = -grid[idx - gridW - 1] - 2f * grid[idx - gridW] - grid[idx - gridW + 1] +
                            grid[idx + gridW - 1] + 2f * grid[idx + gridW] + grid[idx + gridW + 1]
                        val mag = abs(gx2) + abs(gy2)
                        if (mag > 0.55f) strong++
                        checked++
                    }
                }
                edgeDensity = if (checked > 0) strong.toFloat() / checked else 0f
            }

            onStats(
                FrameStats(
                    meanLuminance = meanLum,
                    shadowPercent = shadow / total.toFloat(),
                    highlightPercent = highlight / total.toFloat(),
                    avgRed = (rSum / total).toFloat() / 255f,
                    avgGreen = (gSum / total).toFloat() / 255f,
                    avgBlue = (bSum / total).toFloat() / 255f,
                    saturationApprox = (saturationSum / total).toFloat(),
                    skinRatio = skin / total.toFloat(),
                    skyRatio = sky / total.toFloat(),
                    greenRatio = green / total.toFloat(),
                    warmRatio = warm / total.toFloat(),
                    edgeDensity = edgeDensity,
                    timestampMs = now
                )
            )
        } catch (t: Throwable) {
            // Analysis must never be able to crash capture. Swallow and try the next frame.
            android.util.Log.w("FrameAnalyzer", "analysis failed", t)
        } finally {
            image.close()
        }
    }

    private fun samplesCount(histogram: IntArray) = histogram.sum()
}
