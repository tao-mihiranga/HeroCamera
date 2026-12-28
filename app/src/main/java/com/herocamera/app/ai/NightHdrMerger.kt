package com.herocamera.app.ai

import android.graphics.Bitmap

/**
 * Multi-frame merging for Night mode and the Auto-HDR fallback (the Galaxy M13 has no
 * CameraX Night/HDR extension, so we bracket exposures ourselves).
 *
 * Safety first: callers downscale every frame to a shared ≤2048 px long edge before merging,
 * and merging runs in 256-row strips — peak memory stays at a few captured frames plus one
 * row strip, never a float accumulator over the full 50 MP sensor.
 */
object NightHdrMerger {

    /** Simple temporal average for Night stacking (denoises while brightening via caller EV). */
    fun averageFrames(frames: List<Bitmap>): Bitmap {
        require(frames.isNotEmpty()) { "averageFrames needs at least one frame" }
        val first = frames.first()
        if (frames.size == 1) return first.copy(Bitmap.Config.ARGB_8888, true)
        val w = first.width; val h = first.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val chunkRows = 256
        var y0 = 0
        while (y0 < h) {
            val rows = minOf(chunkRows, h - y0)
            val accumR = LongArray(w * rows); val accumG = LongArray(w * rows); val accumB = LongArray(w * rows)
            for (frame in frames) {
                requireSameSize(frame, w, h)
                val strip = IntArray(w * rows)
                frame.getPixels(strip, 0, w, 0, y0, w, rows)
                for (i in strip.indices) {
                    val p = strip[i]
                    accumR[i] += android.graphics.Color.red(p)
                    accumG[i] += android.graphics.Color.green(p)
                    accumB[i] += android.graphics.Color.blue(p)
                }
            }
            val outStrip = IntArray(w * rows)
            val n = frames.size
            for (i in outStrip.indices) {
                outStrip[i] = android.graphics.Color.argb(
                    255,
                    (accumR[i] / n).toInt().coerceIn(0, 255),
                    (accumG[i] / n).toInt().coerceIn(0, 255),
                    (accumB[i] / n).toInt().coerceIn(0, 255)
                )
            }
            out.setPixels(outStrip, 0, w, 0, y0, w, rows)
            y0 += rows
        }
        return out
    }

    /**
     * Exposure-weighted HDR merge. Each frame is exposure-normalised to the middle exposure,
     * then weighted by how close its luminance lands to mid-grey (the Mertens-style idea,
     * simplified to luminance weights so it stays cheap on the M13).
     */
    fun mergeHdr(framesWithEv: List<Pair<Bitmap, Float>>): Bitmap {
        require(framesWithEv.isNotEmpty()) { "mergeHdr needs at least one frame" }
        val first = framesWithEv.first().first
        if (framesWithEv.size == 1) return first.copy(Bitmap.Config.ARGB_8888, true)
        val w = first.width; val h = first.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val chunkRows = 256
        var y0 = 0
        while (y0 < h) {
            val rows = minOf(chunkRows, h - y0)
            val accR = DoubleArray(w * rows); val accG = DoubleArray(w * rows); val accB = DoubleArray(w * rows)
            val accW = DoubleArray(w * rows)
            for ((frame, ev) in framesWithEv) {
                requireSameSize(frame, w, h)
                val strip = IntArray(w * rows)
                frame.getPixels(strip, 0, w, 0, y0, w, rows)
                val normalise = Math.pow(2.0, -ev.toDouble()) // bring this frame to EV0 brightness
                for (i in strip.indices) {
                    val p = strip[i]
                    val r = android.graphics.Color.red(p) * normalise
                    val g = android.graphics.Color.green(p) * normalise
                    val b = android.graphics.Color.blue(p) * normalise
                    val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                    val distance = lum.coerceIn(0.0, 1.4) - 0.5
                    var weight = Math.exp(-distance * distance / 0.08)
                    if (weight.isNaN() || weight <= 0.0) weight = 1e-6
                    accR[i] += r.coerceIn(0.0, 255.0) * weight
                    accG[i] += g.coerceIn(0.0, 255.0) * weight
                    accB[i] += b.coerceIn(0.0, 255.0) * weight
                    accW[i] += weight
                }
            }
            val outStrip = IntArray(w * rows)
            for (i in outStrip.indices) {
                val inv = 1.0 / accW[i].coerceAtLeast(1e-9)
                outStrip[i] = android.graphics.Color.argb(
                    255,
                    (accR[i] * inv).toInt().coerceIn(0, 255),
                    (accG[i] * inv).toInt().coerceIn(0, 255),
                    (accB[i] * inv).toInt().coerceIn(0, 255)
                )
            }
            out.setPixels(outStrip, 0, w, 0, y0, w, rows)
            y0 += rows
        }
        return out
    }

    private fun requireSameSize(frame: Bitmap, w: Int, h: Int) {
        require(frame.width == w && frame.height == h) {
            "All frames must share dimensions before merging (expected ${w}x${h}, got ${frame.width}x${frame.height})"
        }
    }

    /** Exposure weight used by the unit tests and by mergeHdr (kept pure for testability). */
    fun hdrWeight(normalisedLuminance: Float): Double {
        val distance = (normalisedLuminance.coerceIn(0f, 1.4f) - 0.5f).toDouble()
        val w = Math.exp(-distance * distance / 0.08)
        return if (w.isNaN() || w <= 0.0) 1e-6 else w
    }
}
