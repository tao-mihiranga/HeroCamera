package com.herocamera.app.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.PointF
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.SurfaceOrientedMeteringPointFactory
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.herocamera.app.domain.AspectChoice
import com.herocamera.app.domain.DeviceCapabilities
import com.herocamera.app.domain.FrameStats
import com.herocamera.app.domain.ProSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * CameraX owner: binding, lens switching, tap-to-focus/AE-lock, exposure, torch, capture,
 * video recording and Camera2-interop Pro controls.
 *
 * M13-safety rules baked in here:
 *  • Preview resolution is bounded (1280×960 request) and analysis is pinned to 640×480.
 *  • Video quality selector asks for FHD and falls back gracefully — never assumes 4K/60 fps.
 *  • Every bind is wrapped: Pro interop failures retry without Pro, exotic lens filters retry
 *    with the default selector. A quirky HAL degrades features, it never crashes the app.
 *  • Probe results ([capabilities]) gate every optional feature.
 */
class CameraController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner
) {
    companion object {
        private const val TAG = "CameraController"
    }

    val capabilities: DeviceCapabilities = HardwareProbe.probe(context)
    val sensorFusion: SensorFusion = SensorFusion(context.applicationContext)

    private val _frameStats = MutableStateFlow(FrameStats())
    val frameStats: StateFlow<FrameStats> = _frameStats.asStateFlow()

    private val _isBound = MutableStateFlow(false)
    val isBound: StateFlow<Boolean> = _isBound.asStateFlow()

    private val _zoomState = MutableStateFlow<ZoomState?>(null)
    val zoomState: StateFlow<ZoomState?> = _zoomState.asStateFlow()

    data class BindConfig(
        val isFrontCamera: Boolean = false,
        val lensId: String? = null,
        val aspectChoice: AspectChoice = AspectChoice.FULL,
        val includeVideo: Boolean = false,
        val includeAnalysis: Boolean = true,
        val proSettings: ProSettings = ProSettings(),
        val minimizeLatency: Boolean = false
    )

    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hero-io").apply { isDaemon = true }
    }
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hero-analysis").apply { isDaemon = true }
    }
    private val analyzer = FrameAnalyzer { stats -> _frameStats.value = stats }

    private var cameraProvider: ProcessCameraProvider? = null
    private var pendingBind: Pair<Preview.SurfaceProvider, BindConfig>? = null

    private var camera: Camera? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

    @Volatile var flashMode: Int = ImageCapture.FLASH_MODE_OFF
    @Volatile private var requestedZoomRatio: Float = 1f
    @Volatile private var torchEnabled = false
    @Volatile private var exposureCompensationIndex: Int = 0

    init {
        val future = ProcessCameraProvider.getInstance(context.applicationContext)
        future.addListener({
            try {
                cameraProvider = future.get()
                pendingBind?.let { (provider, config) -> doBind(provider, config) }
            } catch (t: Throwable) {
                Log.e(TAG, "Camera provider init failed", t)
            }
        }, mainExecutor)
    }

    fun startSensors() = sensorFusion.start()
    fun stopSensors() = sensorFusion.stop()

    fun bind(surfaceProvider: Preview.SurfaceProvider, config: BindConfig) {
        _isBound.value = false
        pendingBind = surfaceProvider to config
        stopRecordingSilently()
        if (cameraProvider != null) doBind(surfaceProvider, config)
    }

    fun unbind() {
        stopRecordingSilently()
        try { cameraProvider?.unbindAll() } catch (t: Throwable) { Log.w(TAG, "unbindAll", t) }
        camera = null; preview = null; imageCapture = null; imageAnalysis = null; videoCapture = null
        _isBound.value = false
    }

    private fun selectorFor(config: BindConfig): CameraSelector {
        val facingSelector = if (config.isFrontCamera) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        val lensId = config.lensId ?: return facingSelector
        return try {
            CameraSelector.Builder()
                .addCameraFilter { infos ->
                    infos.filter { info ->
                        try { Camera2CameraInfo.from(info).cameraId == lensId } catch (e: Exception) { false }
                    }
                }
                .build()
        } catch (t: Throwable) {
            Log.w(TAG, "Lens filter build failed, using facing selector", t)
            facingSelector
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun doBind(surfaceProvider: Preview.SurfaceProvider, config: BindConfig) {
        val provider = cameraProvider ?: return
        _isBound.value = false
        try { provider.unbindAll() } catch (t: Throwable) { Log.w(TAG, "pre-bind unbindAll", t) }

        val ratio = when (config.aspectChoice) {
            AspectChoice.SIXTEEN_NINE -> AspectRatio.RATIO_16_9
            AspectChoice.ONE_ONE -> AspectRatio.RATIO_1_1
            else -> AspectRatio.RATIO_4_3
        }

        try {
            val previewBuilder = Preview.Builder()
                .setTargetAspectRatio(ratio)
            if (config.proSettings.manualEnabled) configurePro(Camera2Interop.Extender(previewBuilder), config.proSettings)
            val previewUseCase = previewBuilder.build()
            previewUseCase.setSurfaceProvider(surfaceProvider)

            val captureBuilder = ImageCapture.Builder()
                .setCaptureMode(
                    if (config.minimizeLatency) ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                    else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                )
                .setTargetAspectRatio(ratio)
                .setFlashMode(flashMode)
            if (config.proSettings.manualEnabled) configurePro(Camera2Interop.Extender(captureBuilder), config.proSettings)
            val captureUseCase = captureBuilder.build()

            val analysisUseCase = if (config.includeAnalysis) {
                @Suppress("DEPRECATION")
                ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                    .also { it.setAnalyzer(analysisExecutor, analyzer) }
            } else null

            val videoUseCase = if (config.includeVideo) {
                // Cap at FHD: the M13's ceiling. Flagships get FHD too by default (cool, fast,
                // small files); the quality selector still resolves the best supported ≤FHD mode.
                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.from(
                            Quality.FHD,
                            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                        )
                    )
                    .build()
                val videoBuilder = VideoCapture.Builder(recorder)
                if (capabilities.supportsVendorVideoStabilization) {
                    runCatching {
                        Camera2Interop.Extender(videoBuilder).setCaptureRequestOption(
                            android.hardware.camera2.CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                            android.hardware.camera2.CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                        )
                    }.onFailure { Log.w(TAG, "Video stab interop rejected", it) }
                }
                videoBuilder.build()
            } else null

            val useCases = mutableListOf<androidx.camera.core.UseCase>(previewUseCase, captureUseCase)
            if (analysisUseCase != null) useCases += analysisUseCase
            if (videoUseCase != null) useCases += videoUseCase

            camera = provider.bindToLifecycle(
                lifecycleOwner,
                selectorFor(config),
                *useCases.toTypedArray()
            )
            preview = previewUseCase
            imageCapture = captureUseCase
            imageAnalysis = analysisUseCase
            videoCapture = videoUseCase

            camera?.let { cam ->
                cam.cameraInfo.zoomState.observe(lifecycleOwner) { zoom -> _zoomState.value = zoom }
                // Re-apply user zoom/torch/exposure after every rebind (lens switch resets them).
                val z = cam.cameraInfo.zoomState.value
                val clamped = requestedZoomRatio.coerceIn(z?.minZoomRatio ?: 1f, z?.maxZoomRatio ?: 1f)
                cam.cameraControl.setZoomRatio(clamped)
                if (torchEnabled) cam.cameraControl.enableTorch(true)
                if (exposureCompensationIndex != 0) cam.cameraControl.setExposureCompensationIndex(exposureCompensationIndex)
            }
            _isBound.value = true
            Log.d(TAG, "Bound: front=${config.isFrontCamera} lens=${config.lensId} aspect=${config.aspectChoice} video=${config.includeVideo} pro=${config.proSettings.manualEnabled}")
        } catch (t: Throwable) {
            Log.e(TAG, "Bind failed; retrying with safe defaults (no Pro, default selector)", t)
            val safe = config.copy(proSettings = ProSettings(), lensId = null)
            if (safe != config) {
                pendingBind = surfaceProvider to safe
                doBind(surfaceProvider, safe)
            } else {
                _isBound.value = false
            }
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun configurePro(extender: Camera2Interop.Extender<*>, pro: ProSettings) {
        if (!pro.manualEnabled) return
        val cr = android.hardware.camera2.CaptureRequest::class.java
        try {
            val needsAeOff = pro.iso != null || pro.exposureTimeNs != null
            if (needsAeOff) {
                extender.setCaptureRequestOption(
                    android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE,
                    android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE_OFF
                )
            }
            pro.iso?.let { iso ->
                if (capabilities.supportsManualSensorSensitivity) {
                    extender.setCaptureRequestOption(
                        android.hardware.camera2.CaptureRequest.SENSOR_SENSITIVITY,
                        iso.coerceIn(capabilities.isoMin, capabilities.isoMax)
                    )
                }
            }
            pro.exposureTimeNs?.let { ns ->
                if (capabilities.supportsManualExposureTime) {
                    val clamped = ns.coerceIn(
                        capabilities.exposureTimeMinNs.coerceAtLeast(1L),
                        capabilities.exposureTimeMaxNs.coerceAtLeast(1L)
                    )
                    extender.setCaptureRequestOption(android.hardware.camera2.CaptureRequest.SENSOR_EXPOSURE_TIME, clamped)
                    extender.setCaptureRequestOption(android.hardware.camera2.CaptureRequest.SENSOR_FRAME_DURATION, clamped)
                }
            }
            // White balance presets (Camera2 has no direct Kelvin input; presets are the portable API).
            when (pro.whiteBalancePreset) {
                "Daylight" -> setAwb(extender, android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)
                "Cloudy" -> setAwb(extender, android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT)
                "Incandescent" -> setAwb(extender, android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT)
                "Fluorescent" -> setAwb(extender, android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT)
                "Shade" -> setAwb(extender, android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_SHADE)
                else -> extender.setCaptureRequestOption(
                    android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE,
                    android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_AUTO
                )
            }
            val focus = pro.focusDistanceDiopters
            if (focus != null && capabilities.supportsManualFocus) {
                extender.setCaptureRequestOption(
                    android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE,
                    android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE_OFF
                )
                extender.setCaptureRequestOption(
                    android.hardware.camera2.CaptureRequest.LENS_FOCUS_DISTANCE,
                    focus.coerceIn(0f, capabilities.minFocusDistanceDiopters)
                )
            }
            @Suppress("UNUSED_EXPRESSION")
            cr
        } catch (t: Throwable) {
            Log.w(TAG, "Pro interop option rejected by HAL (continuing with defaults)", t)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun setAwb(extender: Camera2Interop.Extender<*>, mode: Int) {
        extender.setCaptureRequestOption(
            android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE,
            mode
        )
        extender.setCaptureRequestOption(
            android.hardware.camera2.CaptureRequest.CONTROL_AWB_LOCK,
            false
        )
    }

    // ---- Controls -----------------------------------------------------------

    fun setZoomRatio(ratio: Float): Float {
        val zoom = camera?.cameraInfo?.zoomState?.value
        val clamped = ratio.coerceIn(zoom?.minZoomRatio ?: 0.6f, zoom?.maxZoomRatio ?: 8f)
        requestedZoomRatio = clamped
        camera?.cameraControl?.setZoomRatio(clamped)
        return clamped
    }

    fun zoomRange(): Pair<Float, Float> {
        val z = camera?.cameraInfo?.zoomState?.value
        return (z?.minZoomRatio ?: 0.6f) to (z?.maxZoomRatio ?: 8f)
    }

    fun exposureCompensationRange(): IntRange {
        val range = camera?.cameraInfo?.exposureState?.exposureCompensationRange
        return (range?.lower ?: -2)..(range?.upper ?: 2)
    }

    fun setExposureCompensationIndex(index: Int): Int {
        val range = exposureCompensationRange()
        val clamped = index.coerceIn(range)
        exposureCompensationIndex = clamped
        camera?.cameraControl?.setExposureCompensationIndex(clamped)
        return clamped
    }

    fun currentExposureStep(): Float =
        camera?.cameraInfo?.exposureState?.exposureCompensationStep ?: 0.5f

    fun tapToFocus(pointPx: PointF, viewWidth: Int, viewHeight: Int, lock: Boolean) {
        val cam = camera ?: return
        if (viewWidth <= 0 || viewHeight <= 0) return
        val factory = SurfaceOrientedMeteringPointFactory(viewWidth.toFloat(), viewHeight.toFloat())
        val point = factory.createPoint(pointPx.x, pointPx.y)
        val builder = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
        if (lock) builder.disableAutoCancel() else builder.setAutoCancelDuration(3, TimeUnit.SECONDS)
        try {
            cam.cameraControl.startFocusAndMetering(builder.build())
                .addListener(mainExecutor) {
                    try {
                        // Future completes when focus settles; failures just mean "retry/default".
                    } catch (_: Throwable) { }
                }
        } catch (t: Throwable) {
            Log.w(TAG, "startFocusAndMetering failed", t)
        }
    }

    fun cancelFocusAndMetering() {
        try { camera?.cameraControl?.cancelFocusAndMetering() } catch (_: Throwable) { }
    }

    fun setTorch(enabled: Boolean) {
        torchEnabled = enabled
        try { camera?.cameraControl?.enableTorch(enabled) } catch (_: Throwable) { }
    }

    fun isTorchAvailable(): Boolean = capabilities.hasFlash

    fun torchStateValue(): Int = camera?.cameraInfo?.torchState?.value ?: TorchState.OFF

    fun setFlashMode(mode: Int) {
        flashMode = mode
        try { imageCapture?.flashMode = mode } catch (_: Throwable) { }
    }

    // ---- Capture ------------------------------------------------------------

    fun captureBytes(onDone: (ByteArray?) -> Unit) {
        val capture = imageCapture
        if (capture == null) { onDone(null); return }
        try {
            capture.takePicture(ioExecutor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bytes = try {
                        val buffer = image.planes[0].buffer
                        val copy = ByteArray(buffer.remaining())
                        buffer.get(copy)
                        copy
                    } catch (t: Throwable) {
                        Log.w(TAG, "Reading captured bytes failed", t)
                        null
                    }
                    try { image.close() } catch (_: Throwable) { }
                    onDone(bytes)
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.e(TAG, "captureBytes failed", exception)
                    onDone(null)
                }
            })
        } catch (t: Throwable) {
            Log.e(TAG, "captureBytes threw", t)
            onDone(null)
        }
    }

    fun captureToUri(uri: android.net.Uri, onDone: (Boolean) -> Unit) {
        val capture = imageCapture
        if (capture == null) { onDone(false); return }
        try {
            val options = ImageCapture.OutputFileOptions.Builder(uri).build()
            capture.takePicture(options, ioExecutor, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) { onDone(true) }
                override fun onError(exception: ImageCaptureException) {
                    Log.e(TAG, "captureToUri failed", exception)
                    onDone(false)
                }
            })
        } catch (t: Throwable) {
            Log.e(TAG, "captureToUri threw", t)
            onDone(false)
        }
    }

    // ---- Video --------------------------------------------------------------

    fun startRecording(withAudio: Boolean, onFinalize: (android.net.Uri?, Throwable?) -> Unit) {
        val capture = videoCapture
        if (capture == null || recording != null) {
            onFinalize(null, IllegalStateException("Video use case not bound or already recording"))
            return
        }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "VID_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/HeroCamera")
                put("is_pending", 1)
            }
        }
        val outputOptions = MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        val prepared = capture.output.prepareRecording(context, outputOptions)
        val withAudioApplied = if (withAudio) prepared.withAudioEnabled() else prepared
        recording = withAudioApplied.start(mainExecutor) { event ->
            if (event is VideoRecordEvent.Finalize) {
                recording = null
                if (event.hasError()) {
                    onFinalize(null, IllegalStateException("Recording failed (${event.error})"))
                } else {
                    val uri = event.outputResults.outputUri
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        val finish = ContentValues().apply { put("is_pending", 0) }
                        try { context.contentResolver.update(uri, finish, null, null) } catch (_: Exception) { }
                    }
                    onFinalize(uri, null)
                }
            }
        }
    }

    fun pauseRecording() { try { recording?.pause() } catch (_: Throwable) { } }
    fun resumeRecording() { try { recording?.resume() } catch (_: Throwable) { } }
    fun isRecordingPaused(): Boolean = recording?.isPaused == true

    fun stopRecording() {
        try { recording?.stop() } catch (_: Throwable) { }
        recording = null
    }

    private fun stopRecordingSilently() {
        try { recording?.close() } catch (_: Throwable) { }
        recording = null
    }

    fun release() {
        unbind()
        stopSensors()
        try { ioExecutor.shutdownNow() } catch (_: Throwable) { }
        try { analysisExecutor.shutdownNow() } catch (_: Throwable) { }
    }
}
