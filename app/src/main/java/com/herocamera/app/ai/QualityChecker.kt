package com.herocamera.app.ai

import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.herocamera.app.domain.CaptureQuality
import com.herocamera.app.util.BitmapUtils
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

data class FaceAnalysis(
    val hasFace: Boolean = false,
    val eyesClosed: Boolean = false,
    /** Bounding box in the coordinate space of the bitmap passed to [QualityChecker.detectFaces]. */
    val faceBox: RectF? = null
)

/**
 * Post-capture quality gate: Laplacian-variance sharpness on a 1024 px downscale plus ML Kit
 * eye-open probabilities. Runs entirely after the shutter — never during preview — so it can
 * afford a little CPU and still warn instantly with a Retake action.
 */
object QualityChecker {

    /** Below this Laplacian variance a phone photo is, for practical purposes, motion-blurred. */
    const val BLUR_THRESHOLD = 35f

    suspend fun check(bitmap: Bitmap): CaptureQuality {
        val work = BitmapUtils.scaleToMaxDimension(bitmap, 1024)
        val ownsWork = work !== bitmap
        try {
            val sharpness = laplacianVariance(work)
            val faces = detectFaces(work)
            val blurry = sharpness < BLUR_THRESHOLD
            val message = when {
                faces.eyesClosed -> "Closed eyes detected"
                blurry -> "Photo looks blurry — try again"
                else -> ""
            }
            return CaptureQuality(
                sharpnessScore = sharpness,
                isBlurry = blurry,
                eyesClosed = faces.eyesClosed,
                message = message
            )
        } finally {
            if (ownsWork) BitmapUtils.recycleQuietly(work)
        }
    }

    fun laplacianVariance(bitmap: Bitmap): Float {
        val gray = BitmapUtils.grayscaleCopy(bitmap)
        try {
            val w = gray.width; val h = gray.height
            if (w < 5 || h < 5) return 0f
            val pixels = IntArray(w * h)
            gray.getPixels(pixels, 0, w, 0, 0, w, h)
            val values = FloatArray(w * h) { android.graphics.Color.red(pixels[it]).toFloat() }
            var sum = 0.0; var sumSq = 0.0; var count = 0L
            var y = 1
            while (y < h - 1) {
                var x = 1
                while (x < w - 1) {
                    val idx = y * w + x
                    val lap = values[idx - w] + values[idx + w] + values[idx - 1] + values[idx + 1] - 4f * values[idx]
                    sum += lap.toDouble(); sumSq += lap.toDouble() * lap.toDouble(); count++
                    x += 2
                }
                y += 2
            }
            if (count == 0L) return 0f
            val mean = sum / count
            return (sumSq / count - mean * mean).toFloat().coerceAtLeast(0f)
        } finally {
            BitmapUtils.recycleQuietly(gray)
        }
    }

    suspend fun detectFaces(bitmap: Bitmap): FaceAnalysis {
        return try {
            val options = FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
                .build()
            val detector = FaceDetection.getClient(options)
            try {
                val image = InputImage.fromBitmap(bitmap, 0)
                val faces = suspendCancellableCoroutine<List<Face>> { cont ->
                    detector.process(image)
                        .addOnSuccessListener { result ->
                            if (cont.isActive) cont.resume(result)
                        }
                        .addOnFailureListener { error ->
                            if (cont.isActive) cont.resumeWithException(error)
                        }
                }
                val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                if (face == null) {
                    FaceAnalysis(hasFace = false)
                } else {
                    val left = face.leftEyeOpenProbability ?: 1f
                    val right = face.rightEyeOpenProbability ?: 1f
                    val box = face.boundingBox
                    FaceAnalysis(
                        hasFace = true,
                        eyesClosed = left < 0.2f && right < 0.2f,
                        faceBox = RectF(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
                    )
                }
            } finally {
                detector.close()
            }
        } catch (t: Throwable) {
            // Face analysis is advisory; failure must never block saving a photo.
            FaceAnalysis(hasFace = false)
        }
    }

    fun scaledFaceBox(box: RectF, fromWidth: Int, fromHeight: Int, toWidth: Int, toHeight: Int): RectF {
        val sx = max(1, fromWidth).let { toWidth.toFloat() / it }
        val sy = max(1, fromHeight).let { toHeight.toFloat() / it }
        return RectF(box.left * sx, box.top * sy, box.right * sx, box.bottom * sy)
    }
}
