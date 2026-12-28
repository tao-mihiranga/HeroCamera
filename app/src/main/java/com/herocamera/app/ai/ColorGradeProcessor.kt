package com.herocamera.app.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import com.herocamera.app.camera.PhotographicStyle
import com.herocamera.app.camera.StyleParams
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * CPU equivalent of the GLSL preview shader, applied to captured stills.
 *
 * Strategy: hardware-accelerated [ColorMatrix] for saturation/contrast/temperature/sepia,
 * then a chunked row-wise LUT pass for gamma + shadow lift + monochrome + vignette + grain.
 * Rows are processed 256 at a time so even a 12 MP capture never needs a second full-frame
 * pixel array. (Direct, ungraded captures bypass this entirely and keep full sensor resolution.)
 */
object ColorGradeProcessor {

    fun applyStyle(
        source: Bitmap,
        style: PhotographicStyle,
        intensity: Float,
        extraShadowLift: Float = 0f,
        extraHighlightRecovery: Float = 0f,
        extraGamma: Float = 1f
    ): Bitmap {
        val clampedIntensity = intensity.coerceIn(0f, 1f)
        val params = style.params
        val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)

        if (clampedIntensity <= 0.001f && extraShadowLift == 0f && extraGamma == 1f) {
            canvas.drawBitmap(source, 0f, 0f, Paint())
            return result
        }

        val matrix = buildMatrix(params, clampedIntensity)
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }
        canvas.drawBitmap(source, 0f, 0f, paint)

        val needsPixelPass = params.monoMix > 0f || params.vignette > 0f || params.grain > 0f ||
            extraShadowLift > 0.001f || extraGamma != 1f || params.shadowLift > 0f || params.gamma != 1f
        if (needsPixelPass) {
            applyPixelPass(
                bitmap = result,
                intensity = clampedIntensity,
                monoMix = params.monoMix,
                vignette = params.vignette,
                grain = params.grain,
                shadowLift = (params.shadowLift + extraShadowLift).coerceIn(0f, 0.6f),
                gamma = (params.gamma * extraGamma).coerceIn(0.4f, 2.2f),
                highlightRecovery = (params.highlightRecovery + extraHighlightRecovery).coerceIn(0f, 1f)
            )
        }
        return result
    }

    fun applyStyle(source: Bitmap, params: StyleParams, intensity: Float): Bitmap =
        applyStyle(source, PhotographicStyle.STANDARD, intensity, params.shadowLift, 0f, params.gamma)

    private fun buildMatrix(params: StyleParams, intensity: Float): ColorMatrix {
        fun blendValue(original: Float, graded: Float) = original + (graded - original) * intensity

        val saturation = blendValue(1f, if (params.monoMix >= 1f) 0f else params.saturation)
        val contrast = blendValue(1f, params.contrast)
        val exposureFactor = Math.pow(2.0, (params.exposure * intensity).toDouble()).toFloat()
        val brightness255 = (params.brightness * intensity * 255f) + (params.fade * intensity * 22f)

        val m = ColorMatrix()
        m.setSaturation(saturation)

        val rScale = exposureFactor * (1f + params.temperature * 0.16f * intensity)
        val gScale = exposureFactor * (1f + params.tint * 0.05f * intensity)
        val bScale = exposureFactor * (1f - params.temperature * 0.16f * intensity + params.tint * 0.03f * intensity)
        val offset = (1f - contrast) * 127.5f + brightness255

        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                rScale * contrast, 0f, 0f, 0f, offset,
                0f, gScale * contrast, 0f, 0f, offset,
                0f, 0f, bScale * contrast, 0f, offset,
                0f, 0f, 0f, 1f, 0f
            )
        )
        m.postConcat(contrastMatrix)

        if (params.sepiaMix > 0f) {
            val sepia = ColorMatrix(
                floatArrayOf(
                    0.393f, 0.769f, 0.189f, 0f, 0f,
                    0.349f, 0.686f, 0.168f, 0f, 0f,
                    0.272f, 0.534f, 0.131f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            val blended = blendMatrices(m, sepia, params.sepiaMix * intensity)
            return ColorMatrix(blended)
        }
        return m
    }

    private fun blendMatrices(a: ColorMatrix, b: ColorMatrix, fraction: Float): FloatArray {
        val av = a.array; val bv = b.array
        return FloatArray(20) { i ->
            val isAlphaRow = i in 15..19
            if (isAlphaRow) av[i] else av[i] + (bv[i] - av[i]) * fraction
        }
    }

    private fun applyPixelPass(
        bitmap: Bitmap,
        intensity: Float,
        monoMix: Float,
        vignette: Float,
        grain: Float,
        shadowLift: Float,
        gamma: Float,
        highlightRecovery: Float
    ) {
        val w = bitmap.width; val h = bitmap.height
        val lut = IntArray(256) { v ->
            val x = v / 255f
            var y = x.pow(gamma)
            y += shadowLift * (1f - y) * (1f - y)
            // Highlight soft-compression mirrored from the shader (grey-axis approximation).
            if (y > 0.72f) y -= (y - 0.72f) * 0.18f * highlightRecovery
            (y.coerceIn(0f, 1f) * 255f).toInt()
        }
        val random = java.util.Random(42)
        val chunkRows = 256
        val cx = w / 2f; val cy = h / 2f
        val maxDist = sqrt(cx * cx + cy * cy).coerceAtLeast(1f)
        var y0 = 0
        while (y0 < h) {
            val rows = minOf(chunkRows, h - y0)
            val pixels = IntArray(w * rows)
            bitmap.getPixels(pixels, 0, w, 0, y0, w, rows)
            for (row in 0 until rows) {
                val absY = y0 + row
                val dy = (absY - cy) / maxDist
                for (x in 0 until w) {
                    val idx = row * w + x
                    val p = pixels[idx]
                    var r = lut[android.graphics.Color.red(p)]
                    var g = lut[android.graphics.Color.green(p)]
                    var b = lut[android.graphics.Color.blue(p)]

                    if (monoMix > 0f && vignette >= 0f) {
                        val gray = (0.299f * r + 0.587f * g + 0.114f * b).toInt()
                        val mix = monoMix * intensity
                        r = (r + (gray - r) * mix).toInt()
                        g = (g + (gray - g) * mix).toInt()
                        b = (b + (gray - b) * mix).toInt()
                    }
                    if (vignette > 0f) {
                        val dx = (x - cx) / maxDist
                        val dist = sqrt(dx * dx + dy * dy)
                        val f = 1f - vignette * intensity * 0.55f * smoothstep(0.4f, 1f, dist)
                        r = (r * f).toInt(); g = (g * f).toInt(); b = (b * f).toInt()
                    }
                    if (grain > 0f) {
                        val delta = ((random.nextFloat() - 0.5f) * grain * 255f * intensity).toInt()
                        r += delta; g += delta; b += delta
                    }
                    pixels[idx] = android.graphics.Color.argb(
                        android.graphics.Color.alpha(p),
                        r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)
                    )
                }
            }
            bitmap.setPixels(pixels, 0, w, 0, y0, w, rows)
            y0 += rows
        }
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
