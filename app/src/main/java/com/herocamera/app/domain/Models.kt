package com.herocamera.app.domain

/** Top-level capture modes shown in the mode pill. DOCUMENT is a PHOTO sub-flow with OCR afterwards. */
enum class CameraMode(val label: String) {
    PHOTO("Photo"),
    PORTRAIT("Portrait"),
    DOCUMENT("Document"),
    PANO("Pano"),
    SPHERE("360°"),
    NIGHT("Night"),
    VIDEO("Video"),
    PRO("Pro"),
    SELFIE("Selfie")
}

enum class VideoVariant(val label: String) { NORMAL("Video"), SLOW_MOTION("Slo-mo"), TIME_LAPSE("Time-lapse") }

enum class GridType(val label: String) {
    OFF("Off"), THIRDS("3×3"), FOURTHS("4×4"), GOLDEN("Golden"), CROSS("Cross")
}

enum class AspectChoice(val label: String, val widthOverHeight: Float) {
    FULL("Full", 4f / 3f),
    FOUR_THREE("4:3", 4f / 3f),
    SIXTEEN_NINE("16:9", 16f / 9f),
    ONE_ONE("1:1", 1f)
}

enum class OverlayBlend(val label: String) { GHOST("Ghost"), SPLIT("Split"), EDGE("Edge outline") }

enum class SceneType(val label: String) {
    AUTO("Auto"),
    NIGHT("Night"),
    PORTRAIT("Portrait"),
    FOOD("Food"),
    LANDSCAPE("Landscape"),
    DOCUMENT("Document"),
    SKY("Sky")
}

/** A physical lens discovered from Camera2 characteristics (e.g. Galaxy M13: 5 MP ultrawide + 50 MP main). */
data class LensInfo(
    val cameraId: String,
    val focalLengthMm: Float,
    /** Focal length relative to the primary (main) back lens: ~0.5 for ultrawide, 1.0 for main. */
    val zoomRelativeToMain: Float,
    val isFront: Boolean,
    val sensorOrientationDegrees: Int,
    val pixelArrayWidth: Int,
    val pixelArrayHeight: Int
) {
    val label: String
        get() {
            val v = zoomRelativeToMain
            val formatted = if (kotlin.math.abs(v - v.toInt().toFloat()) < 0.05f) v.toInt().toString() else "%.1f".format(v)
            return "${formatted}×"
        }
}

/**
 * Everything the app needs to know about the host device, probed once at startup.
 * On the Galaxy M13 (Exynos 850) this typically reports: 1080p30 max video, no RAW,
 * LIMITED hardware level, a 0.5× ultrawide + 1× main lens pair, no OIS, AE/AF available.
 * Every UI slider that depends on these values is hidden/disabled when unsupported.
 */
data class DeviceCapabilities(
    val backLenses: List<LensInfo> = emptyList(),
    val frontLenses: List<LensInfo> = emptyList(),
    val primaryBackLensId: String? = null,
    val sensorOrientationBackDegrees: Int = 90,
    val sensorOrientationFrontDegrees: Int = 270,
    val hardwareLevel: String = "UNKNOWN",
    val hasFlash: Boolean = false,
    val supportsRaw: Boolean = false,
    val supportsManualSensorSensitivity: Boolean = false,
    val isoMin: Int = 100,
    val isoMax: Int = 3200,
    val supportsManualExposureTime: Boolean = false,
    val exposureTimeMinNs: Long = 0L,
    val exposureTimeMaxNs: Long = 0L,
    val supportsManualFocus: Boolean = false,
    /** Minimum focus distance in diopters (Camera2 LENS_INFO_MINIMUM_FOCUS_DISTANCE). */
    val minFocusDistanceDiopters: Float = 0f,
    val supportsOpticalStabilization: Boolean = false,
    val supportsVendorVideoStabilization: Boolean = false,
    val maxVideoWidth: Int = 1920,
    val maxVideoHeight: Int = 1080,
    val maxFpsUpperBound: Int = 30,
    val maxPhotoWidth: Int = 0,
    val maxPhotoHeight: Int = 0,
    val deviceSummary: String = "Unknown device"
) {
    val maxZoomFromLenses: Float get() = backLenses.maxOfOrNull { it.zoomRelativeToMain } ?: 1f
    /** True when a slow-motion frame-rate range above 30 fps exists (not on the M13). */
    val supportsHighFrameRate: Boolean get() = maxFpsUpperBound > 30
}

/** Per-frame statistics produced by the 640×480 analysis stream. Never touches full-res frames. */
data class FrameStats(
    val meanLuminance: Float = 0.5f,       // 0..1
    val shadowPercent: Float = 0f,         // fraction of pixels with lum < 0.12
    val highlightPercent: Float = 0f,      // fraction of pixels with lum > 0.88
    val avgRed: Float = 0f,
    val avgGreen: Float = 0f,
    val avgBlue: Float = 0f,
    val saturationApprox: Float = 0f,      // 0..1
    val skinRatio: Float = 0f,
    val skyRatio: Float = 0f,
    val greenRatio: Float = 0f,
    val warmRatio: Float = 0f,
    val edgeDensity: Float = 0f,           // 0..1, cheap Sobel sampled density (computed every other frame)
    val timestampMs: Long = 0L
)

/** Orientation + electronic-stabilisation state from the sensor-fusion engine. */
data class LevelInfo(
    val rollDegrees: Float = 0f,
    val pitchDegrees: Float = 0f,
    /** Unwrapped azimuth in degrees; used to drive panorama / 360° capture guidance. */
    val yawDegrees: Float = 0f,
    /** Crop offset in UV space for shader EIS, roughly clamped to ±0.04. */
    val eisOffsetX: Float = 0f,
    val eisOffsetY: Float = 0f,
    val isAligned: Boolean = false
)

data class SceneDetection(
    val type: SceneType = SceneType.AUTO,
    val confidence: Float = 0f,
    val suggestedExposureCompensation: Float = 0f
)

data class CaptureQuality(
    val sharpnessScore: Float = 0f,   // Laplacian variance on a 1024px downscale; < ~35 reads as blurry
    val isBlurry: Boolean = false,
    val eyesClosed: Boolean = false,
    val message: String = ""
)

/** Camera2-interop manual controls. A null field means "leave to AE/AF". */
data class ProSettings(
    val manualEnabled: Boolean = false,
    val iso: Int? = null,
    val exposureTimeNs: Long? = null,
    val whiteBalancePreset: String = "Auto",
    val focusDistanceDiopters: Float? = null // null = autofocus
)
