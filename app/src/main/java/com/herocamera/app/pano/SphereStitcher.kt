package com.herocamera.app.pano

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.roundToInt

data class SphereFrame(val bitmap: Bitmap, val yawDegrees: Float, val pitchDegrees: Float)
data class SphereTarget(val yawDegrees: Float, val pitchDegrees: Float, val label: String)

/**
 * Minimal equirectangular 360° stitcher.
 *
 * The user is guided through a target list (ring at pitch 0°, then +35° and −35° diagonals).
 * Each captured frame is placed into a 3072×1536 equirect canvas by its gyro yaw/pitch using a
 * planar approximation of that frame's frustum (~58° horizontal FOV for the M13 main lens in
 * portrait). First-frame-wins per pixel keeps memory bounded; uncovered pixels (poles/seams)
 * are filled by horizontal smear so the result always renders as a complete sphere in the viewer.
 *
 * This is intentionally approximate: true optical-flow blending (OpenCV/stitching libraries)
 * belongs behind this same contract on devices that can afford the native dependency.
 */
object SphereStitcher {

    const val OUTPUT_WIDTH = 3072
    const val OUTPUT_HEIGHT = 1536
    const val HORIZONTAL_FOV_DEGREES = 58f
    const val FRAME_MAX_DIMENSION = 1024

    fun targets(): List<SphereTarget> {
        val list = mutableListOf<SphereTarget>()
        for (yaw in listOf(0f, 45f, 90f, 135f, 180f, 225f, 270f, 315f)) {
            list += SphereTarget(normaliseYaw(yaw), 0f, "Middle ring")
        }
        for (yaw in listOf(0f, 90f, 180f, 270f)) {
            list += SphereTarget(normaliseYaw(yaw), 35f, "Tilt up")
        }
        for (yaw in listOf(45f, 135f, 225f, 315f)) {
            list += SphereTarget(normaliseYaw(yaw), -35f, "Tilt down")
        }
        return list
    }

    fun normaliseYaw(yaw: Float): Float {
        var y = yaw % 360f
        if (y > 180f) y -= 360f
        if (y < -180f) y += 360f
        return y
    }

    fun yawDeltaDegrees(from: Float, to: Float): Float = normaliseYaw(to - from)

    fun stitch(frames: List<SphereFrame>): Bitmap? {
        if (frames.isEmpty()) return null
        val outW = OUTPUT_WIDTH; val outH = OUTPUT_HEIGHT
        val canvas = IntArray(outW * outH)
        val covered = BooleanArray(outW * outH)

        for (frame in frames) {
            val bmp = frame.bitmap
            val fw = bmp.width; val fh = bmp.height
            if (fw <= 0 || fh <= 0) continue
            val pixels = IntArray(fw * fh)
            bmp.getPixels(pixels, 0, fw, 0, 0, fw, fh)

            val verticalFov = (HORIZONTAL_FOV_DEGREES * fh.toFloat() / fw.toFloat()).coerceIn(35f, 110f)
            val halfYawPx = ((HORIZONTAL_FOV_DEGREES / 2f) / 360f * outW).toInt()
            val centerX = ((normaliseYaw(frame.yawDegrees) + 180f) / 360f * outW).toInt()
            val topPitch = frame.pitchDegrees + verticalFov / 2f
            val bottomPitch = frame.pitchDegrees - verticalFov / 2f
            val yTop = ((90f - topPitch) / 180f * outH).toInt().coerceIn(0, outH - 1)
            val yBottom = ((90f - bottomPitch) / 180f * outH).toInt().coerceAtLeast(yTop).coerceAtMost(outH - 1)

            for (outY in yTop..yBottom) {
                val pitch = 90f - (outY.toFloat() / outH * 180f)
                val deltaPitch = pitch - frame.pitchDegrees
                val srcY = ((0.5f - deltaPitch / verticalFov) * fh).toInt()
                if (srcY !in 0 until fh) continue
                for (offset in -halfYawPx..halfYawPx) {
                    val deltaYaw = offset.toFloat() / outW * 360f
                    val srcX = ((deltaYaw / HORIZONTAL_FOV_DEGREES + 0.5f) * fw).toInt()
                    if (srcX !in 0 until fw) continue
                    val outX = ((centerX + offset) % outW + outW) % outW
                    val idx = outY * outW + outX
                    if (!covered[idx]) {
                        canvas[idx] = pixels[srcY * fw + srcX]
                        covered[idx] = true
                    }
                }
            }
        }

        fillUncoveredBySmear(canvas, covered, outW, outH)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        out.setPixels(canvas, 0, outW, 0, 0, outW, outH)
        return out
    }

    private fun fillUncoveredBySmear(canvas: IntArray, covered: BooleanArray, w: Int, h: Int) {
        for (y in 0 until h) {
            val row = y * w
            // Seed from the rightmost covered pixel so leading gaps wrap-fill sensibly.
            var seed: Int? = null
            for (x in w - 1 downTo 0) {
                if (covered[row + x]) { seed = canvas[row + x]; break }
            }
            var last = seed
            for (x in 0 until w) {
                val idx = row + x
                if (covered[idx]) {
                    last = canvas[idx]
                } else if (last != null) {
                    canvas[idx] = last
                    covered[idx] = true
                }
            }
            // Any still-uncovered prefix (entire row empty) gets a mid-sky colour.
            for (x in 0 until w) {
                val idx = row + x
                if (!covered[idx]) {
                    canvas[idx] = android.graphics.Color.rgb(110, 140, 170)
                    covered[idx] = true
                }
            }
        }
    }

    /** Angular distance used by the guidance UI to light the target dot green. */
    fun angularError(target: SphereTarget, currentYaw: Float, currentPitch: Float): Float {
        val dy = abs(yawDeltaDegrees(currentYaw, target.yawDegrees))
        val dp = abs(currentPitch - target.pitchDegrees)
        return kotlin.math.sqrt(dy * dy + dp * dp)
    }

    fun snap(v: Float): Float = v.roundToInt().toFloat()
}
