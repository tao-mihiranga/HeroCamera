package com.herocamera.app.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Log
import com.herocamera.app.domain.DeviceCapabilities
import com.herocamera.app.domain.LensInfo

/**
 * Runtime capability probe.
 *
 * Samsung budget devices (Galaxy M13) expose quirky/partial Camera2 feature sets, and vendor
 * CameraX extensions are often absent. Therefore HeroCamera never assumes features: it queries
 * [CameraCharacteristics] once, records what the device can really do, and the rest of the app
 * falls back gracefully (CPU tone mapping instead of extensions, capped 1080p30 instead of 4K,
 * software EIS instead of OIS, no RAW slider, ...). Probe failures for an individual camera
 * are caught and skipped — a single odd HAL camera must never crash the camera app.
 */
object HardwareProbe {

    private const val TAG = "HardwareProbe"

    fun probe(context: Context): DeviceCapabilities {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return DeviceCapabilities(deviceSummary = "${Build.MANUFACTURER} ${Build.MODEL}")
        val back = mutableListOf<LensInfo>()
        val front = mutableListOf<LensInfo>()
        var primaryBack: LensInfo? = null

        val cameraIds = try { cameraManager.cameraIdList.toList() } catch (e: Exception) {
            Log.w(TAG, "cameraIdList failed", e); emptyList()
        }

        for (id in cameraIds) {
            val chars = try { cameraManager.getCameraCharacteristics(id) } catch (e: Exception) {
                Log.w(TAG, "getCameraCharacteristics($id) failed", e); continue
            }
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
                ?: CameraCharacteristics.LENS_FACING_BACK
            val isFront = facing == CameraCharacteristics.LENS_FACING_FRONT
            val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            // Some HALs report the widest focal length only; take the minimum (widest) as representative.
            val focal = focalLengths?.minOrNull() ?: 4.7f
            val pixelSize = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val lens = LensInfo(
                cameraId = id,
                focalLengthMm = focal,
                zoomRelativeToMain = 1f, // patched below once the primary lens is known
                isFront = isFront,
                sensorOrientationDegrees = chars.get(CameraCharacteristics.SENSOR_INFO_ORIENTATION) ?: 90,
                pixelArrayWidth = pixelSize?.width ?: 0,
                pixelArrayHeight = pixelSize?.height ?: 0
            )
            if (isFront) front += lens else back += lens

            if (!isFront) {
                // The "main" lens is the back lens with the largest sensor (50 MP on the M13).
                val area = lens.pixelArrayWidth.toLong() * lens.pixelArrayHeight.toLong()
                val primaryArea = primaryBack?.let { it.pixelArrayWidth.toLong() * it.pixelArrayHeight.toLong() } ?: -1L
                if (area > primaryArea) primaryBack = lens
            }
        }

        val primaryFocal = primaryBack?.focalLengthMm?.takeIf { it > 0f } ?: 4.7f
        fun relabel(lenses: List<LensInfo>) = lenses.map { it.copy(zoomRelativeToMain = (it.focalLengthMm / primaryFocal).coerceIn(0.3f, 4f)) }
        val backRelabelled = relabel(back).sortedBy { it.zoomRelativeToMain }
        val frontRelabelled = relabel(front)

        // Use the primary back camera's characteristics for the headline capability flags.
        val primaryChars = primaryBack?.let {
            try { cameraManager.getCameraCharacteristics(it.cameraId) } catch (e: Exception) { null }
        }
        val caps = primaryChars?.let { extractCapabilities(it) } ?: DeviceCapabilities()

        // Cap photo/video sizes to what the scaler map really offers (no 4K/60fps bluffing on the M13).
        val (maxPhotoW, maxPhotoH) = primaryChars?.let { maxJpegSize(it) } ?: (0 to 0)
        val (maxVideoW, maxVideoH) = primaryChars?.let { maxVideoSizeCapped(it) } ?: (1920 to 1080)

        return caps.copy(
            backLenses = backRelabelled,
            frontLenses = frontRelabelled,
            primaryBackLensId = primaryBack?.cameraId,
            sensorOrientationBackDegrees = primaryBack?.sensorOrientationDegrees ?: 90,
            sensorOrientationFrontDegrees = frontRelabelled.firstOrNull()?.sensorOrientationDegrees ?: 270,
            maxPhotoWidth = maxPhotoW,
            maxPhotoHeight = maxPhotoH,
            maxVideoWidth = maxVideoW,
            maxVideoHeight = maxVideoH,
            deviceSummary = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        )
    }

    private fun extractCapabilities(chars: CameraCharacteristics): DeviceCapabilities {
        val level = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            else -> "UNKNOWN"
        }
        val aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.toList().orEmpty()
        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toList().orEmpty()
        val sensitivityRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val exposureRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        val maxFps = fpsRanges?.maxOfOrNull { it.upper } ?: 30
        val availableCaps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList().orEmpty()
        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toList().orEmpty()
        val videoStabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList().orEmpty()

        return DeviceCapabilities(
            hardwareLevel = level,
            hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
            supportsRaw = availableCaps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW_SENSOR) ||
                (chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW_SENSOR) == true),
            supportsManualSensorSensitivity = sensitivityRange != null &&
                aeModes.contains(CameraCharacteristics.CONTROL_AE_MODE_OFF),
            isoMin = sensitivityRange?.lower ?: 100,
            isoMax = sensitivityRange?.upper ?: 3200,
            supportsManualExposureTime = exposureRange != null &&
                aeModes.contains(CameraCharacteristics.CONTROL_AE_MODE_OFF),
            exposureTimeMinNs = exposureRange?.lower ?: 0L,
            exposureTimeMaxNs = exposureRange?.upper ?: 0L,
            supportsManualFocus = (chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f &&
                afModes.isNotEmpty(),
            minFocusDistanceDiopters = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
            supportsOpticalStabilization = oisModes.contains(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION_ON),
            supportsVendorVideoStabilization = videoStabModes.contains(CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_ON),
            maxFpsUpperBound = maxFps
        )
    }

    private fun maxJpegSize(chars: CameraCharacteristics): Pair<Int, Int> {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return 0 to 0
        val sizes = try { map.getOutputSizes(ImageFormat.JPEG) } catch (e: Exception) { null } ?: return 0 to 0
        val best = sizes.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: return 0 to 0
        return best.width to best.height
    }

    private fun maxVideoSizeCapped(chars: CameraCharacteristics): Pair<Int, Int> {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return 1920 to 1080
        @Suppress("DEPRECATION")
        val sizes = try { map.getOutputSizes(android.view.Surface::class.java) } catch (e: Exception) { null }
            ?: return 1920 to 1080
        // Prefer the largest size that fits 1080p height; flagships may offer more but we cap by
        // device class in the recorder selector. This value is an upper bound, not a mandate.
        val within1080 = sizes.filter { it.height <= 1080 && it.width <= 1920 }
        val best = (within1080.ifEmpty { sizes.toList() }).maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: return 1920 to 1080
        return best.width to best.height
    }
}
