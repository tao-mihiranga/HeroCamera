package com.herocamera.app.pano

import android.graphics.Bitmap
import com.herocamera.app.util.BitmapUtils
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class PanoFrame(val bitmap: Bitmap, val yawDegrees: Float)

/**
 * Guided panorama stitcher (no OpenCV dependency).
 *
 * Frames are captured while the gyro reports steady yaw progress (~35–45° apart). Consecutive
 * frames are aligned by strip-template matching: the right strip of frame N is matched against
 * the left strip of frame N+1 on a 256 px grayscale downscale (sum-of-absolute-differences over
 * a sampled grid), giving a horizontal advance per frame. The final canvas is then composited
 * with a linear feather across each overlap so seams soften instead of hard-cutting.
 *
 * This is a robust-enough approximation for casual daytime panos on a budget phone; it
 * deliberately trades sub-pixel bundle adjustment for predictable memory use and no native libs.
 */
object PanoramaStitcher {

    const val FRAME_MAX_DIMENSION = 1024
    const val MAX_OUTPUT_WIDTH = 8192

    fun stitch(frames: List<PanoFrame>): Bitmap? {
        if (frames.size < 2) return null
        val normalised = frames.map { normaliseHeight(it.bitmap, frames.first().bitmap.height) }
        val frameW = normalised.first().width
        val frameH = normalised.first().height
        if (frameW <= 0 || frameH <= 0) return null

        val advances = mutableListOf<Int>()
        for (i in 1 until normalised.size) {
            val advance = estimateAdvancePx(normalised[i - 1], normalised[i], frameW)
            advances += advance
        }
        val starts = mutableListOf(0)
        for (advance in advances) starts += starts.last() + advance
        var totalWidth = starts.last() + frameW
        if (totalWidth <= 0) return null

        // Bound the output on huge sweeps by scaling the whole canvas down uniformly.
        var scale = 1f
        if (totalWidth > MAX_OUTPUT_WIDTH) scale = MAX_OUTPUT_WIDTH.toFloat() / totalWidth
        val outW = (totalWidth * scale).toInt().coerceAtLeast(1)
        val outH = max(1, (frameH * scale).toInt())
        val scaledStarts = starts.map { (it * scale).toInt() }
        val scaledFrameW = max(1, (frameW * scale).toInt())

        val scaledFrames = if (scale < 1f) {
            normalised.map { Bitmap.createScaledBitmap(it, scaledFrameW, outH, true) }
        } else normalised

        val result = composite(scaledFrames, scaledStarts, scaledFrameW, outW, outH)
        if (scaledFrames !== normalised) {
            scaledFrames.forEach { BitmapUtils.recycleQuietly(it) }
        }
        normalised.forEachIndexed { index, bmp ->
            if (bmp !== frames[index].bitmap) BitmapUtils.recycleQuietly(bmp)
        }
        return result
    }

    private fun normaliseHeight(bitmap: Bitmap, targetHeight: Int): Bitmap {
        if (bitmap.height == targetHeight) return bitmap
        val newW = max(1, (bitmap.width.toFloat() * targetHeight / bitmap.height.toFloat()).toInt())
        return Bitmap.createScaledBitmap(bitmap, newW, targetHeight, true)
    }

    /** Horizontal advance (px in full-frame space) of [curr]'s origin relative to [prev]'s. */
    fun estimateAdvancePx(prev: Bitmap, curr: Bitmap, frameWidthPx: Int = curr.width): Int {
        val lowW = 256
        val lowH = max(16, (prev.height.toFloat() * lowW / max(1, prev.width)).toInt())
        val prevSmall = Bitmap.createScaledBitmap(prev, lowW, lowH, true)
        val currSmall = Bitmap.createScaledBitmap(curr, lowW, lowH, true)
        val prevGray = grayscaleValues(prevSmall)
        val currGray = grayscaleValues(currSmall)
        BitmapUtils.recycleQuietly(prevSmall)
        BitmapUtils.recycleQuietly(currSmall)

        val stripW = (lowW * 0.30f).toInt().coerceIn(8, lowW)
        val minAdvance = (lowW * 0.30f).toInt()
        val maxAdvance = (lowW * 0.92f).toInt()
        var bestAdvance = (lowW * 0.62f).toInt()
        var bestError = Double.MAX_VALUE

        var advance = minAdvance
        while (advance <= maxAdvance) {
            var errorSum = 0.0
            var count = 0
            var y = 2
            while (y < lowH - 2) {
                var lx = 0
                while (lx < stripW) {
                    val prevX = advance + lx
                    if (prevX in 0 until lowW) {
                        val idx = y * lowW
                        errorSum += abs(prevGray[idx + prevX] - currGray[idx + lx]).toDouble()
                        count++
                    }
                    lx += 2
                }
                y += 3
            }
            val meanError = if (count > 0) errorSum / count else Double.MAX_VALUE
            if (meanError < bestError) {
                bestError = meanError
                bestAdvance = advance
            }
            advance += 2
        }
        val scaleToFull = frameWidthPx.toFloat() / lowW.coerceAtLeast(1)
        return (bestAdvance * scaleToFull).toInt().coerceIn((frameWidthPx * 0.25f).toInt(), frameWidthPx)
    }

    private fun composite(
        frames: List<Bitmap>,
        starts: List<Int>,
        frameW: Int,
        outW: Int,
        outH: Int
    ): Bitmap {
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val chunkRows = 256
        val framePixels = frames.map { IntArray(it.width * it.height) }
        frames.forEachIndexed { index, bmp ->
            bmp.getPixels(framePixels[index], 0, bmp.width, 0, 0, bmp.width, bmp.height)
        }
        try {
            var y0 = 0
            while (y0 < outH) {
                val rows = minOf(chunkRows, outH - y0)
                val outStrip = IntArray(outW * rows)
                for (row in 0 until rows) {
                    val y = y0 + row
                    var current = 0
                    for (x in 0 until outW) {
                        while (current + 1 < starts.size && x >= starts[current + 1]) current++
                        val start = starts[current]
                        val localX = x - start
                        val frame = frames[current]
                        val srcY = (y * frame.height / outH.coerceAtLeast(1)).coerceIn(0, frame.height - 1)
                        if (localX !in 0 until frame.width) {
                            outStrip[row * outW + x] = android.graphics.Color.BLACK
                            continue
                        }
                        val currentPixel = framePixels[current][srcY * frame.width + localX]
                        // Feather with the previous frame inside the overlap zone.
                        if (current > 0) {
                            val prevEnd = starts[current] + (frameW - (starts[current] - starts[current - 1]))
                            val overlap = prevEnd - starts[current]
                            if (overlap > 0 && x in starts[current] until prevEnd) {
                                val prevFrame = frames[current - 1]
                                val prevLocalX = x - starts[current - 1]
                                if (prevLocalX in 0 until prevFrame.width) {
                                    val prevPixel = framePixels[current - 1][srcY * prevFrame.width + prevLocalX]
                                    val t = (x - starts[current]).toFloat() / overlap.toFloat() // 0 prev → 1 current
                                    outStrip[row * outW + x] = blend(prevPixel, currentPixel, t)
                                    continue
                                }
                            }
                        }
                        outStrip[row * outW + x] = currentPixel
                    }
                }
                out.setPixels(outStrip, 0, outW, 0, y0, outW, rows)
                y0 += rows
            }
        } finally {
            framePixels.forEach { /* IntArrays are GC'd; bitmaps are recycled by caller */ }
        }
        return out
    }

    private fun blend(prev: Int, curr: Int, t: Float): Int {
        fun mix(a: Int, b: Int) = (a + (b - a) * t).toInt().coerceIn(0, 255)
        return android.graphics.Color.argb(
            255,
            mix(android.graphics.Color.red(prev), android.graphics.Color.red(curr)),
            mix(android.graphics.Color.green(prev), android.graphics.Color.green(curr)),
            mix(android.graphics.Color.blue(prev), android.graphics.Color.blue(curr))
        )
    }

    private fun grayscaleValues(bitmap: Bitmap): FloatArray {
        val gray = BitmapUtils.grayscaleCopy(bitmap)
        val w = gray.width; val h = gray.height
        val pixels = IntArray(w * h)
        gray.getPixels(pixels, 0, w, 0, 0, w, h)
        BitmapUtils.recycleQuietly(gray)
        return FloatArray(w * h) { android.graphics.Color.red(pixels[it]) / 255f }
    }
}
