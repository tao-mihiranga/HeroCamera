package com.herocamera.app.ai

import android.graphics.Bitmap
import android.graphics.PointF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizerOptions
import com.herocamera.app.util.BitmapUtils
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

data class Quad(val topLeft: PointF, val topRight: PointF, val bottomRight: PointF, val bottomLeft: PointF)

/**
 * Document scanner: Sobel edge energy → extreme-corner quad heuristics → homography
 * perspective warp → autocontrast → ML Kit OCR.
 *
 * Deliberately OpenCV-free (no native stitching/warp dependency to bloat the M13 APK):
 * corner extremes work well when the user frames the document inside the on-screen guide,
 * and we return null rather than inventing a bad quad — the UI then falls back to a
 * straightened full-frame capture with OCR still available.
 */
object DocumentScanner {

    fun detectDocumentQuad(source: Bitmap): Quad? {
        // Work on a 512-ish grayscale copy for speed; map coordinates back at the end.
        val work = BitmapUtils.scaleToMaxDimension(source, 512)
        val ownsWork = work !== source
        try {
            val gray = BitmapUtils.grayscaleCopy(work)
            val w = gray.width; val h = gray.height
            if (w < 32 || h < 32) return null
            val pixels = IntArray(w * h)
            gray.getPixels(pixels, 0, w, 0, 0, w, h)
            BitmapUtils.recycleQuietly(gray)
            val values = FloatArray(w * h) { android.graphics.Color.red(pixels[it]) / 255f }

            val magnitudes = FloatArray(w * h)
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val i = y * w + x
                    val gx = -values[i - w - 1] - 2f * values[i - 1] - values[i + w - 1] +
                        values[i - w + 1] + 2f * values[i + 1] + values[i + w + 1]
                    val gy = -values[i - w - 1] - 2f * values[i - w] - values[i - w + 1] +
                        values[i + w - 1] + 2f * values[i + w] + values[i + w + 1]
                    magnitudes[i] = abs(gx) + abs(gy)
                }
            }
            val sorted = magnitudes.copyOf().sortedArray()
            val p90 = sorted[(0.90f * (sorted.size - 1)).toInt()]
            val threshold = maxOf(0.35f, p90 * 0.55f)

            var tl: PointF? = null; var br: PointF? = null; var tr: PointF? = null; var bl: PointF? = null
            var tlScore = Float.MAX_VALUE; var brScore = -Float.MAX_VALUE
            var trScore = -Float.MAX_VALUE; var blScore = Float.MAX_VALUE
            for (y in 1 until h - 1 step 2) {
                for (x in 1 until w - 1 step 2) {
                    if (magnitudes[y * w + x] < threshold) continue
                    val sum = (x + y).toFloat(); val diff = (x - y).toFloat()
                    if (sum < tlScore) { tlScore = sum; tl = PointF(x.toFloat(), y.toFloat()) }
                    if (sum > brScore) { brScore = sum; br = PointF(x.toFloat(), y.toFloat()) }
                    if (diff > trScore) { trScore = diff; tr = PointF(x.toFloat(), y.toFloat()) }
                    if (diff < blScore) { blScore = diff; bl = PointF(x.toFloat(), y.toFloat()) }
                }
            }
            val cornerTL = tl ?: return null; val cornerBR = br ?: return null
            val cornerTR = tr ?: return null; val cornerBL = bl ?: return null

            // Sanity: corners must enclose a plausible document area and be roughly convex.
            val frameArea = (w * h).toFloat()
            val quad = Quad(cornerTL, cornerTR, cornerBR, cornerBL)
            val area = polygonArea(quad)
            if (area < frameArea * 0.18f) return null
            if (!isConvex(quad)) return null
            val minEdge = minOf(
                dist(cornerTL, cornerTR), dist(cornerTR, cornerBR),
                dist(cornerBR, cornerBL), dist(cornerBL, cornerTL)
            )
            if (minEdge < min(w, h) * 0.18f) return null

            if (!ownsWork) return quad
            val sx = source.width.toFloat() / w; val sy = source.height.toFloat() / h
            fun map(p: PointF) = PointF(p.x * sx, p.y * sy)
            return Quad(map(cornerTL), map(cornerTR), map(cornerBR), map(cornerBL))
        } finally {
            if (ownsWork) BitmapUtils.recycleQuietly(work)
        }
    }

    fun perspectiveWarp(source: Bitmap, quad: Quad): Bitmap {
        val topWidth = dist(quad.topLeft, quad.topRight)
        val bottomWidth = dist(quad.bottomLeft, quad.bottomRight)
        val leftHeight = dist(quad.topLeft, quad.bottomLeft)
        val rightHeight = dist(quad.topRight, quad.bottomRight)
        val outW = ((topWidth + bottomWidth) / 2f).toInt().coerceIn(200, 1600)
        val avgH = ((leftHeight + rightHeight) / 2f)
        val outH = (outW * (avgH / ((topWidth + bottomWidth) / 2f).coerceAtLeast(1f))).toInt().coerceIn(200, 2000)

        val dst = listOf(
            PointF(0f, 0f), PointF((outW - 1).toFloat(), 0f),
            PointF((outW - 1).toFloat(), (outH - 1).toFloat()), PointF(0f, (outH - 1).toFloat())
        )
        val src = listOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
        val h = solveHomography(dst, src) ?: return source.copy(Bitmap.Config.ARGB_8888, true)

        val srcPixels = IntArray(source.width * source.height)
        source.getPixels(srcPixels, 0, source.width, 0, 0, source.width, source.height)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val outPixels = IntArray(outW * outH)
        for (y in 0 until outH) {
            for (x in 0 until outW) {
                val denom = h[6] * x + h[7] * y + 1f
                val sx = (h[0] * x + h[1] * y + h[2]) / denom
                val sy = (h[3] * x + h[4] * y + h[5]) / denom
                outPixels[y * outW + x] = bilinear(srcPixels, source.width, source.height, sx, sy)
            }
        }
        out.setPixels(outPixels, 0, outW, 0, 0, outW, outH)
        return out
    }

    fun enhanceDocument(source: Bitmap): Bitmap {
        val gray = BitmapUtils.grayscaleCopy(source)
        val w = gray.width; val h = gray.height
        val pixels = IntArray(w * h)
        gray.getPixels(pixels, 0, w, 0, 0, w, h)
        BitmapUtils.recycleQuietly(gray)
        val values = IntArray(w * h) { android.graphics.Color.red(pixels[it]) }
        val sorted = values.copyOf().sortedArray()
        if (sorted.isEmpty()) return source.copy(Bitmap.Config.ARGB_8888, true)
        val lo = sorted[(0.02f * (sorted.size - 1)).toInt()].toFloat()
        val hi = sorted[(0.98f * (sorted.size - 1)).toInt()].toFloat().coerceAtLeast(lo + 1f)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val outPixels = IntArray(w * h)
        for (i in values.indices) {
            val v = (((values[i] - lo) / (hi - lo)) * 255f).toInt().coerceIn(0, 255)
            outPixels[i] = android.graphics.Color.argb(255, v, v, v)
        }
        out.setPixels(outPixels, 0, w, 0, 0, w, h)
        return out
    }

    suspend fun recognizeText(bitmap: Bitmap): String {
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = suspendCancellableCoroutine { cont ->
                client.process(image)
                    .addOnSuccessListener { text -> if (cont.isActive) cont.resume(text.text) }
                    .addOnFailureListener { error -> if (cont.isActive) cont.resumeWithException(error) }
            }
            result
        } catch (t: Throwable) {
            ""
        } finally {
            client.close()
        }
    }

    private fun bilinear(pixels: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        if (x < 0f || y < 0f || x > w - 1 || y > h - 1) return android.graphics.Color.WHITE
        val x0 = x.toInt().coerceIn(0, w - 2)
        val y0 = y.toInt().coerceIn(0, h - 2)
        val fx = (x - x0).coerceIn(0f, 1f); val fy = (y - y0).coerceIn(0f, 1f)
        fun channel(get: (Int) -> Int): Int {
            val p00 = get(pixels[y0 * w + x0]); val p10 = get(pixels[y0 * w + x0 + 1])
            val p01 = get(pixels[(y0 + 1) * w + x0]); val p11 = get(pixels[(y0 + 1) * w + x0 + 1])
            val top = p00 + (p10 - p00) * fx
            val bottom = p01 + (p11 - p01) * fx
            return (top + (bottom - top) * fy).toInt().coerceIn(0, 255)
        }
        return android.graphics.Color.argb(
            255,
            channel { android.graphics.Color.red(it) },
            channel { android.graphics.Color.green(it) },
            channel { android.graphics.Color.blue(it) }
        )
    }

    /** Gaussian elimination for the 8×8 homography system h[8], with h[8]=1. */
    private fun solveHomography(from: List<PointF>, to: List<PointF>): FloatArray? {
        if (from.size != 4 || to.size != 4) return null
        val a = Array(8) { FloatArray(9) }
        for (i in 0 until 4) {
            val x = from[i].x; val y = from[i].y; val u = to[i].x; val v = to[i].y
            a[2 * i] = floatArrayOf(x, y, 1f, 0f, 0f, 0f, -u * x, -u * y, u)
            a[2 * i + 1] = floatArrayOf(0f, 0f, 0f, x, y, 1f, -v * x, -v * y, v)
        }
        for (col in 0 until 8) {
            var pivot = col
            for (row in col + 1 until 8) {
                if (abs(a[row][col]) > abs(a[pivot][col])) pivot = row
            }
            if (abs(a[pivot][col]) < 1e-9f) return null
            if (pivot != col) { val tmp = a[pivot]; a[pivot] = a[col]; a[col] = tmp }
            val div = a[col][col]
            for (j in col until 9) a[col][j] /= div
            for (row in 0 until 8) {
                if (row == col) continue
                val factor = a[row][col]
                if (factor == 0f) continue
                for (j in col until 9) a[row][j] -= factor * a[col][j]
            }
        }
        return FloatArray(8) { a[it][8] }
    }

    private fun dist(a: PointF, b: PointF): Float {
        val dx = a.x - b.x; val dy = a.y - b.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun polygonArea(q: Quad): Float {
        val pts = listOf(q.topLeft, q.topRight, q.bottomRight, q.bottomLeft)
        var sum = 0f
        for (i in pts.indices) {
            val p = pts[i]; val n = pts[(i + 1) % pts.size]
            sum += p.x * n.y - n.x * p.y
        }
        return abs(sum) / 2f
    }

    private fun isConvex(q: Quad): Boolean {
        val pts = listOf(q.topLeft, q.topRight, q.bottomRight, q.bottomLeft)
        var sign = 0
        for (i in pts.indices) {
            val a = pts[i]; val b = pts[(i + 1) % pts.size]; val c = pts[(i + 2) % pts.size]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            val s = when { cross > 0f -> 1; cross < 0f -> -1; else -> 0 }
            if (s != 0) {
                if (sign == 0) sign = s else if (sign != s) return false
            }
        }
        return true
    }
}
