package com.herocamera.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import android.util.Log
import androidx.camera.core.ImageCapture
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.herocamera.app.ai.ColorGradeProcessor
import com.herocamera.app.ai.DocumentScanner
import com.herocamera.app.ai.EnhancePipeline
import com.herocamera.app.ai.NightHdrMerger
import com.herocamera.app.ai.PortraitBlur
import com.herocamera.app.ai.QualityChecker
import com.herocamera.app.ai.SceneDetector
import com.herocamera.app.camera.CameraController
import com.herocamera.app.camera.PhotographicStyle
import com.herocamera.app.data.MediaRepository
import com.herocamera.app.data.SettingsRepository
import com.herocamera.app.data.UserSettings
import com.herocamera.app.domain.AspectChoice
import com.herocamera.app.domain.CameraMode
import com.herocamera.app.domain.CaptureQuality
import com.herocamera.app.domain.DeviceCapabilities
import com.herocamera.app.domain.FrameStats
import com.herocamera.app.domain.GridType
import com.herocamera.app.domain.LevelInfo
import com.herocamera.app.domain.OverlayBlend
import com.herocamera.app.domain.ProSettings
import com.herocamera.app.domain.SceneDetection
import com.herocamera.app.domain.SceneType
import com.herocamera.app.domain.VideoVariant
import com.herocamera.app.pano.PanoFrame
import com.herocamera.app.pano.PanoramaStitcher
import com.herocamera.app.pano.SphereFrame
import com.herocamera.app.pano.SphereStitcher
import com.herocamera.app.pano.SphereTarget
import com.herocamera.app.util.BitmapUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

/** Dynamic light-correction parameters derived from the live histogram. */
data class LightCorrectionParams(
    val shadowLift: Float = 0f,
    val highlightRecovery: Float = 0f,
    val gamma: Float = 1f
) {
    val isActive: Boolean get() = shadowLift > 0.01f || highlightRecovery > 0.01f || gamma != 1f
    companion object {
        fun fromStats(stats: FrameStats): LightCorrectionParams {
            val lift = (stats.shadowPercent * 1.5f).coerceIn(0f, 0.35f)
            val highlight = (stats.highlightPercent * 1.6f).coerceIn(0f, 0.6f)
            val gamma = (1f - lift * 0.45f).coerceIn(0.78f, 1.05f)
            return LightCorrectionParams(lift, highlight, gamma)
        }
        val INACTIVE = LightCorrectionParams()
    }
}

data class GhostState(
    val bitmap: Bitmap? = null,
    val edgeBitmap: Bitmap? = null,
    val uri: Uri? = null,
    val blend: OverlayBlend = OverlayBlend.GHOST,
    val visible: Boolean = true,
    val locked: Boolean = false,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scale: Float = 1f,
    val rotationDegrees: Float = 0f,
    val splitFraction: Float = 0.5f
) {
    val isActive: Boolean get() = bitmap != null
}

data class EnhanceSession(
    val sourceUri: Uri? = null,
    val originalPreview: Bitmap? = null,
    val enhancedPreview: Bitmap? = null,
    val strength: Float = 0.75f,
    val portraitBlur: Float = 0f,
    val isProcessing: Boolean = false,
    val hasEnhancedPreview: Boolean = false
)

data class DocumentSession(
    val sourceUri: Uri? = null,
    val preview: Bitmap? = null,
    val quad: com.herocamera.app.ai.Quad? = null,
    val warped: Bitmap? = null,
    val ocrText: String = "",
    val isProcessing: Boolean = false
)

data class PanoUiState(
    val isActive: Boolean = false,
    val framesCount: Int = 0,
    val isStitching: Boolean = false,
    val startYawDegrees: Float = 0f,
    val lastCaptureYawDegrees: Float = 0f
)

data class SphereUiState(
    val isActive: Boolean = false,
    val framesCount: Int = 0,
    val currentTargetIndex: Int = 0,
    val isStitching: Boolean = false,
    val startYawDegrees: Float = 0f,
    val startPitchDegrees: Float = 0f
) {
    val currentTarget: SphereTarget? get() = SphereStitcher.targets().getOrNull(currentTargetIndex)
}

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    companion object { private const val TAG = "CameraVM" }

    private val settingsRepository = SettingsRepository(application)
    private val mediaRepository = MediaRepository(application)

    val settings: StateFlow<UserSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserSettings())

    val capabilities: DeviceCapabilities
        get() = controller?.capabilities ?: DeviceCapabilities()

    private var controller: CameraController? = null
    private var attachedController: CameraController? = null

    private val _mode = MutableStateFlow(CameraMode.PHOTO)
    val mode: StateFlow<CameraMode> = _mode.asStateFlow()

    private val _videoVariant = MutableStateFlow(VideoVariant.NORMAL)
    val videoVariant: StateFlow<VideoVariant> = _videoVariant.asStateFlow()

    private val _isFrontCamera = MutableStateFlow(false)
    val isFrontCamera: StateFlow<Boolean> = _isFrontCamera.asStateFlow()

    private val _selectedLensId = MutableStateFlow<String?>(null)
    val selectedLensId: StateFlow<String?> = _selectedLensId.asStateFlow()

    private val _zoomRatio = MutableStateFlow(1f)
    val zoomRatio: StateFlow<Float> = _zoomRatio.asStateFlow()

    private val _flashMode = MutableStateFlow(ImageCapture.FLASH_MODE_OFF)
    val flashMode: StateFlow<Int> = _flashMode.asStateFlow()

    private val _torchOn = MutableStateFlow(false)
    val torchOn: StateFlow<Boolean> = _torchOn.asStateFlow()

    private val _timerSeconds = MutableStateFlow(0)
    val timerSeconds: StateFlow<Int> = _timerSeconds.asStateFlow()

    private val _timerCountdown = MutableStateFlow<Int?>(null)
    val timerCountdown: StateFlow<Int?> = _timerCountdown.asStateFlow()

    private val _frameStats = MutableStateFlow(FrameStats())
    val frameStats: StateFlow<FrameStats> = _frameStats.asStateFlow()

    private val _level = MutableStateFlow(LevelInfo())
    val level: StateFlow<LevelInfo> = _level.asStateFlow()

    private val _scene = MutableStateFlow(SceneDetection())
    val scene: StateFlow<SceneDetection> = _scene.asStateFlow()

    private val _focusLocked = MutableStateFlow(false)
    val focusLocked: StateFlow<Boolean> = _focusLocked.asStateFlow()

    private val _exposureStops = MutableStateFlow(0f)
    val exposureStops: StateFlow<Float> = _exposureStops.asStateFlow()

    private val _proSettings = MutableStateFlow(ProSettings())
    val proSettings: StateFlow<ProSettings> = _proSettings.asStateFlow()

    private val _portraitBlurIntensity = MutableStateFlow(0.7f)
    val portraitBlurIntensity: StateFlow<Float> = _portraitBlurIntensity.asStateFlow()

    private val _isCapturing = MutableStateFlow(false)
    val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _isRecordingPaused = MutableStateFlow(false)
    val isRecordingPaused: StateFlow<Boolean> = _isRecordingPaused.asStateFlow()

    private val _recordingSeconds = MutableStateFlow(0L)
    val recordingSeconds: StateFlow<Long> = _recordingSeconds.asStateFlow()

    private val _lastCaptureUri = MutableStateFlow<Uri?>(null)
    val lastCaptureUri: StateFlow<Uri?> = _lastCaptureUri.asStateFlow()

    private val _lastThumbnail = MutableStateFlow<Bitmap?>(null)
    val lastThumbnail: StateFlow<Bitmap?> = _lastThumbnail.asStateFlow()

    private val _qualityWarning = MutableStateFlow<CaptureQuality?>(null)
    val qualityWarning: StateFlow<CaptureQuality?> = _qualityWarning.asStateFlow()

    private val _showCompare = MutableStateFlow(false)
    val showCompare: StateFlow<Boolean> = _showCompare.asStateFlow()

    private val _ghost = MutableStateFlow(GhostState())
    val ghost: StateFlow<GhostState> = _ghost.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _enhanceSession = MutableStateFlow(EnhanceSession())
    val enhanceSession: StateFlow<EnhanceSession> = _enhanceSession.asStateFlow()
    private var enhanceFaceBoxPreview: RectF? = null
    private var enhancePreviewJob: Job? = null

    private val _documentSession = MutableStateFlow(DocumentSession())
    val documentSession: StateFlow<DocumentSession> = _documentSession.asStateFlow()

    private val _pano = MutableStateFlow(PanoUiState())
    val pano: StateFlow<PanoUiState> = _pano.asStateFlow()
    private val panoFrames = mutableListOf<PanoFrame>()

    private val _sphere = MutableStateFlow(SphereUiState())
    val sphere: StateFlow<SphereUiState> = _sphere.asStateFlow()
    private val sphereFrames = mutableListOf<SphereFrame>()

    private var captureJob: Job? = null
    private var burstJob: Job? = null
    private var recordingTimerJob: Job? = null
    private var messageJob: Job? = null
    private var sceneStyleAppliedFor: SceneType? = null

    /** Set by the UI from the RECORD_AUDIO permission state; gates recorder audio. */
    @Volatile var audioPermissionGranted: Boolean = false

    init {
        viewModelScope.launch { refreshThumbnail() }
    }

    fun attach(newController: CameraController) {
        controller = newController
        if (attachedController === newController) return
        attachedController = newController
        if (_selectedLensId.value == null && !newController.capabilities.backLenses.isEmpty()) {
            _selectedLensId.value = newController.capabilities.primaryBackLensId
        }
        viewModelScope.launch {
            newController.frameStats.collect { stats ->
                _frameStats.value = stats
                onFrameStats(stats)
            }
        }
        viewModelScope.launch {
            newController.sensorFusion.level.collect { _level.value = it }
        }
    }

    private fun onFrameStats(stats: FrameStats) {
        if (!settings.value.sceneOptimizerEnabled) {
            if (_scene.value.type != SceneType.AUTO) _scene.value = SceneDetection()
            return
        }
        val mode = _mode.value
        if (mode == CameraMode.VIDEO || mode == CameraMode.PANO || mode == CameraMode.SPHERE) return
        val detected = SceneDetector.fromStats(stats, faceDetected = mode == CameraMode.PORTRAIT || mode == CameraMode.SELFIE)
        _scene.value = detected
        // Subtle auto-tuning: when confidently in a recognisable scene and the user is on the
        // neutral style, suggest-apply the matching photographic style once per scene.
        val suggested = suggestedStyleFor(detected)
        if (suggested != null && settings.value.style == PhotographicStyle.STANDARD &&
            sceneStyleAppliedFor != detected.type
        ) {
            sceneStyleAppliedFor = detected.type
            viewModelScope.launch { settingsRepository.setStyle(suggested) }
            showMessage("${detected.type.label} scene — ${suggested.label} applied")
        }
    }

    private fun suggestedStyleFor(detection: SceneDetection): PhotographicStyle? {
        if (detection.confidence < 0.6f) return null
        return when (detection.type) {
            SceneType.FOOD -> PhotographicStyle.VIVID_WARM
            SceneType.LANDSCAPE -> PhotographicStyle.VIVID
            SceneType.SKY -> PhotographicStyle.VIVID_COOL
            SceneType.PORTRAIT -> PhotographicStyle.VIBRANT
            SceneType.NIGHT -> PhotographicStyle.VIVID
            else -> null
        }
    }

    // ---- Simple setters -----------------------------------------------------

    fun setMode(newMode: CameraMode) {
        if (_isRecording.value && newMode != CameraMode.VIDEO) {
            showMessage("Stop recording first")
            return
        }
        if (_mode.value == CameraMode.PANO && newMode != CameraMode.PANO) cancelPano()
        if (_mode.value == CameraMode.SPHERE && (newMode != CameraMode.SPHERE)) cancelSphere()
        if (newMode == CameraMode.SELFIE) {
            _isFrontCamera.value = true
            _selectedLensId.value = null
            _zoomRatio.value = 1f
            controller?.setZoomRatio(1f)
        } else if (_isFrontCamera.value && newMode != CameraMode.SELFIE) {
            _isFrontCamera.value = false
            _selectedLensId.value = controller?.capabilities?.primaryBackLensId
            _zoomRatio.value = 1f
            controller?.setZoomRatio(1f)
        }
        if (newMode == CameraMode.PANO && _pano.value.framesCount == 0 && !_pano.value.isActive) startPano()
        if (newMode == CameraMode.SPHERE && !_sphere.value.isActive) startSphere()
        _mode.value = newMode
    }

    fun setVideoVariant(variant: VideoVariant) {
        _videoVariant.value = variant
        if (variant != VideoVariant.NORMAL && !capabilities.supportsHighFrameRate) {
            // Recorded at the highest supported rate (30 fps on the M13) — graceful fallback.
            showMessage("${variant.label} not supported here — recording at highest available rate")
        }
    }

    fun flipCamera() {
        if (_isRecording.value) { showMessage("Stop recording first"); return }
        val toFront = !_isFrontCamera.value
        _isFrontCamera.value = toFront
        _selectedLensId.value = if (toFront) null else controller?.capabilities?.primaryBackLensId
        _zoomRatio.value = 1f
        controller?.setZoomRatio(1f)
        if (toFront && _mode.value != CameraMode.SELFIE) _mode.value = CameraMode.SELFIE
        if (!toFront && _mode.value == CameraMode.SELFIE) _mode.value = CameraMode.PHOTO
    }

    fun selectLens(lensId: String, zoomEquivalent: Float) {
        if (_isRecording.value) { showMessage("Stop recording first"); return }
        _selectedLensId.value = lensId
        _zoomRatio.value = zoomEquivalent
        controller?.setZoomRatio(zoomEquivalent)
    }

    fun setZoom(ratio: Float) {
        val applied = controller?.setZoomRatio(ratio) ?: ratio
        _zoomRatio.value = applied
    }

    fun zoomByFactor(factor: Float) {
        if (_isRecording.value) return
        setZoom((_zoomRatio.value * factor).coerceIn(0.4f, 16f))
    }

    fun cycleFlash() {
        val next = when (_flashMode.value) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
            ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
            else -> ImageCapture.FLASH_MODE_OFF
        }
        _flashMode.value = next
        controller?.setFlashMode(next)
        if (next != ImageCapture.FLASH_MODE_OFF && !capabilities.hasFlash) showMessage("Flash not available on this device")
    }

    fun setFlashMode(mode: Int) {
        _flashMode.value = mode
        controller?.setFlashMode(mode)
    }

    fun toggleTorch() {
        if (!capabilities.hasFlash) { showMessage("Torch not available on this device"); return }
        val next = !_torchOn.value
        _torchOn.value = next
        controller?.setTorch(next)
    }

    fun setTorch(enabled: Boolean) {
        _torchOn.value = enabled
        controller?.setTorch(enabled)
    }

    fun setTimerSeconds(seconds: Int) { _timerSeconds.value = seconds }

    fun setExposureStops(stops: Float) {
        val step = controller?.currentExposureStep() ?: 0.5f
        val index = (stops / step.coerceAtLeast(0.1f)).roundToInt()
        val appliedIndex = controller?.setExposureCompensationIndex(index) ?: index
        _exposureStops.value = appliedIndex * step
    }

    fun tapToFocus(pointPx: PointF, viewWidth: Int, viewHeight: Int, lock: Boolean) {
        controller?.tapToFocus(pointPx, viewWidth, viewHeight, lock)
        _focusLocked.value = lock
    }

    fun resetFocus() {
        controller?.cancelFocusAndMetering()
        _focusLocked.value = false
        setExposureStops(0f)
    }

    fun setProSettings(pro: ProSettings) { _proSettings.value = pro }
    fun setPortraitBlurIntensity(value: Float) { _portraitBlurIntensity.value = value.coerceIn(0f, 1f) }

    fun showMessage(text: String) {
        _message.value = text
        messageJob?.cancel()
        messageJob = viewModelScope.launch {
            delay(3_500)
            if (_message.value == text) _message.value = null
        }
    }

    fun dismissMessage() { _message.value = null }

    // ---- Settings passthrough ----------------------------------------------

    fun setStyle(style: PhotographicStyle) = viewModelScope.launch { settingsRepository.setStyle(style) }
    fun setStyleIntensity(value: Float) = viewModelScope.launch { settingsRepository.setStyleIntensity(value) }
    fun setLightCorrection(value: Boolean) = viewModelScope.launch { settingsRepository.setLightCorrection(value) }
    fun setAiAutoIso(value: Boolean) = viewModelScope.launch { settingsRepository.setAiAutoIso(value) }
    fun setSoftwareEis(value: Boolean) = viewModelScope.launch { settingsRepository.setSoftwareEis(value) }
    fun setSceneOptimizer(value: Boolean) = viewModelScope.launch { settingsRepository.setSceneOptimizer(value) }
    fun setAutoHdr(value: Boolean) = viewModelScope.launch { settingsRepository.setAutoHdr(value) }
    fun setAutoEnhance(value: Boolean) = viewModelScope.launch { settingsRepository.setAutoEnhance(value) }
    fun setQualityWarning(value: Boolean) = viewModelScope.launch { settingsRepository.setQualityWarning(value) }
    fun setGrid(value: GridType) = viewModelScope.launch { settingsRepository.setGrid(value) }
    fun setAspect(value: AspectChoice) = viewModelScope.launch { settingsRepository.setAspect(value) }
    fun setGhostOpacity(value: Float) = viewModelScope.launch { settingsRepository.setGhostOpacity(value) }
    fun setMirrorSelfie(value: Boolean) = viewModelScope.launch { settingsRepository.setMirrorSelfie(value) }
    fun setCompareAfter(value: Boolean) = viewModelScope.launch { settingsRepository.setCompareAfter(value) }
    fun setVideoAudio(value: Boolean) = viewModelScope.launch { settingsRepository.setVideoAudio(value) }

    // ---- Ghost overlay ------------------------------------------------------

    fun loadGhostUri(uri: Uri) {
        viewModelScope.launch {
            val bitmap = withContext(Dispatchers.IO) { BitmapUtils.decodeDownscaledFromUri(getApplication(), uri, 1600) }
            if (bitmap == null) { showMessage("Could not load that image"); return@launch }
            val edge = withContext(Dispatchers.Default) { BitmapUtils.edgeOutlineBitmap(bitmap) }
            val previous = _ghost.value
            _ghost.value = previous.copy(
                bitmap = bitmap, edgeBitmap = edge, uri = uri,
                visible = true, locked = false,
                offsetX = 0f, offsetY = 0f, scale = 1f, rotationDegrees = 0f,
                blend = OverlayBlend.GHOST, splitFraction = 0.5f
            )
            recycleDelayed(previous.bitmap)
            recycleDelayed(previous.edgeBitmap)
            showMessage("Ghost overlay ready — drag, pinch and rotate to align")
        }
    }

    private fun updateGhost(transform: (GhostState) -> GhostState) {
        _ghost.value = transform(_ghost.value)
    }

    fun setGhostVisible(visible: Boolean) = updateGhost { it.copy(visible = visible) }
    fun toggleGhostVisible() = updateGhost { it.copy(visible = !it.visible) }
    fun setGhostLocked(locked: Boolean) = updateGhost { it.copy(locked = locked) }
    fun setGhostBlend(blend: OverlayBlend) = updateGhost { it.copy(blend = blend) }
    fun setGhostSplit(fraction: Float) = updateGhost { it.copy(splitFraction = fraction.coerceIn(0f, 1f)) }
    fun transformGhost(panX: Float, panY: Float, zoomFactor: Float, rotationDelta: Float) = updateGhost {
        it.copy(
            offsetX = it.offsetX + panX,
            offsetY = it.offsetY + panY,
            scale = (it.scale * zoomFactor).coerceIn(0.15f, 6f),
            rotationDegrees = it.rotationDegrees + rotationDelta
        )
    }
    fun resetGhostTransform() = updateGhost { it.copy(offsetX = 0f, offsetY = 0f, scale = 1f, rotationDegrees = 0f) }

    fun clearGhost() {
        val previous = _ghost.value
        _ghost.value = GhostState(blend = previous.blend)
        recycleDelayed(previous.bitmap)
        recycleDelayed(previous.edgeBitmap)
    }

    // ---- Capture orchestration ---------------------------------------------

    fun captureSingle() {
        if (_isCapturing.value) return
        captureJob?.cancel()
        captureJob = viewModelScope.launch { doCaptureWithTimer() }
    }

    fun cancelCapture() {
        captureJob?.cancel()
        _timerCountdown.value = null
        _isCapturing.value = false
    }

    private suspend fun doCaptureWithTimer() {
        val seconds = _timerSeconds.value
        if (seconds > 0) {
            _isCapturing.value = true
            for (remaining in seconds downTo 1) {
                _timerCountdown.value = remaining
                delay(1_000)
            }
            _timerCountdown.value = null
        }
        doCapture()
    }

    fun startBurst() {
        if (burstJob?.isActive == true || _isRecording.value) return
        burstJob = viewModelScope.launch {
            while (true) {
                doCapture(burst = true)
                delay(300)
            }
        }
    }

    fun stopBurst() {
        burstJob?.cancel()
        burstJob = null
    }

    private suspend fun doCapture(burst: Boolean = false) {
        val cam = controller ?: run { showMessage("Camera not ready"); return }
        if (_isCapturing.value && !burst) return
        _isCapturing.value = true
        val mode = _mode.value
        val settingsNow = settings.value
        val usedGhost = _ghost.value.isActive
        try {
            when (mode) {
                CameraMode.PANO -> { capturePanoFrame(); return }
                CameraMode.SPHERE -> { captureSphereFrame(); return }
                CameraMode.VIDEO -> { return }
                CameraMode.DOCUMENT -> { captureDocumentPhoto(cam); return }
                else -> {
                    if (burst) {
                        captureDirect(cam, settingsNow, usedGhost)
                    } else if (mode == CameraMode.NIGHT) {
                        captureNight(cam, settingsNow, usedGhost)
                    } else if (settingsNow.autoHdrEnabled && mode == CameraMode.PHOTO) {
                        captureHdr(cam, settingsNow, usedGhost)
                    } else if (needsPostProcessing(settingsNow, mode)) {
                        captureProcessed(cam, settingsNow, mode, usedGhost)
                    } else {
                        captureDirect(cam, settingsNow, usedGhost)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Capture failed", t)
            showMessage("Capture failed — please try again")
        } finally {
            _isCapturing.value = false
        }
    }

    private fun lightParams(settingsNow: UserSettings): LightCorrectionParams =
        if (settingsNow.lightCorrectionEnabled) LightCorrectionParams.fromStats(_frameStats.value)
        else LightCorrectionParams.INACTIVE

    private fun needsPostProcessing(settingsNow: UserSettings, mode: CameraMode): Boolean {
        if (mode == CameraMode.PORTRAIT || mode == CameraMode.SELFIE) return true
        if (settingsNow.autoEnhanceAfterCapture) return true
        val light = lightParams(settingsNow)
        val styleActive = settingsNow.style != PhotographicStyle.STANDARD && settingsNow.styleIntensity > 0.01f
        return styleActive || (light.isActive && (light.shadowLift > 0.08f || light.highlightRecovery > 0.15f))
    }

    private suspend fun captureDirect(cam: CameraController, settingsNow: UserSettings, usedGhost: Boolean) {
        val uri = withContext(Dispatchers.IO) { mediaRepository.createPendingPhotoUri() }
        if (uri == null) { showMessage("Could not create photo file"); return }
        val ok = captureToUriSuspend(cam, uri)
        if (!ok) {
            withContext(Dispatchers.IO) { mediaRepository.delete(uri) }
            showMessage("Photo capture failed")
            return
        }
        withContext(Dispatchers.IO) { mediaRepository.finishPending(uri) }
        onPhotoSaved(uri, usedGhost, settingsNow)
    }

    private suspend fun captureProcessed(
        cam: CameraController, settingsNow: UserSettings, mode: CameraMode, usedGhost: Boolean
    ) {
        val bytes = captureBytesSuspend(cam) ?: run { showMessage("Photo capture failed"); return }
        var bitmap: Bitmap = withContext(Dispatchers.IO) {
            BitmapUtils.decodeDownscaledFromBytes(bytes, 4096)
        } ?: run { showMessage("Photo capture failed"); return }

        if (mode == CameraMode.SELFIE) {
            if (settingsNow.mirrorSelfieEnabled) {
                val flipped = BitmapUtils.rotate(bitmap, 0f, flipHorizontal = true)
                if (flipped !== bitmap) BitmapUtils.recycleQuietly(bitmap)
                bitmap = flipped
            }
            bitmap = withContext(Dispatchers.Default) { applySelfieSmoothing(bitmap) }
        }

        if (mode == CameraMode.PORTRAIT) {
            bitmap = withContext(Dispatchers.Default) {
                applyPortraitBlurTo(bitmap, _portraitBlurIntensity.value)
            }
        }

        val light = lightParams(settingsNow)
        if (settingsNow.styleIntensity > 0.01f || light.isActive) {
            val graded = withContext(Dispatchers.Default) {
                ColorGradeProcessor.applyStyle(
                    source = bitmap,
                    style = settingsNow.style,
                    intensity = settingsNow.styleIntensity,
                    extraShadowLift = light.shadowLift,
                    extraHighlightRecovery = light.highlightRecovery,
                    extraGamma = light.gamma
                )
            }
            if (graded !== bitmap) BitmapUtils.recycleQuietly(bitmap)
            bitmap = graded
        }

        if (settingsNow.autoEnhanceAfterCapture) {
            val enhanced = withContext(Dispatchers.Default) { EnhancePipeline.enhance(bitmap, 0.7f) }
            if (enhanced !== bitmap) BitmapUtils.recycleQuietly(bitmap)
            bitmap = enhanced
        }

        val uri = withContext(Dispatchers.IO) { mediaRepository.saveBitmapToMediaStore(bitmap) }
        BitmapUtils.recycleQuietly(bitmap)
        if (uri == null) { showMessage("Could not save photo"); return }
        onPhotoSaved(uri, usedGhost, settingsNow)
    }

    private suspend fun captureNight(cam: CameraController, settingsNow: UserSettings, usedGhost: Boolean) {
        val frames = mutableListOf<Bitmap>()
        try {
            val step = cam.currentExposureStep().coerceAtLeast(0.1f)
            val evSteps = listOf(1, 2, 2, 3) // ≈ +0.5, +1, +1, +1.5 stops (step-size dependent)
            for (index in evSteps) {
                cam.setExposureCompensationIndex(index)
                delay(180)
                val bytes = captureBytesSuspend(cam) ?: continue
                val bmp = withContext(Dispatchers.IO) { BitmapUtils.decodeDownscaledFromBytes(bytes, 2048) }
                if (bmp != null) frames += bmp
            }
            if (frames.isEmpty()) { showMessage("Night capture failed"); return }

            var merged = withContext(Dispatchers.Default) { NightHdrMerger.averageFrames(frames) }
            frames.forEach { if (it !== merged) BitmapUtils.recycleQuietly(it) }
            frames.clear()
            if (_frameStats.value.meanLuminance < 0.30f) {
                val brightened = withContext(Dispatchers.Default) { EnhancePipeline.brighten(merged, 0.7f) }
                if (brightened !== merged) BitmapUtils.recycleQuietly(merged)
                merged = brightened
            }
            val light = lightParams(settingsNow)
            val graded = withContext(Dispatchers.Default) {
                ColorGradeProcessor.applyStyle(merged, settingsNow.style, settingsNow.styleIntensity, light.shadowLift, light.highlightRecovery, light.gamma)
            }
            if (graded !== merged) BitmapUtils.recycleQuietly(merged)
            val uri = withContext(Dispatchers.IO) { mediaRepository.saveBitmapToMediaStore(graded) }
            BitmapUtils.recycleQuietly(graded)
            if (uri == null) { showMessage("Could not save photo"); return }
            onPhotoSaved(uri, usedGhost, settingsNow)
        } finally {
            frames.forEach { BitmapUtils.recycleQuietly(it) }
            cam.setExposureCompensationIndex(0)
            _exposureStops.value = 0f
        }
    }

    private suspend fun captureHdr(cam: CameraController, settingsNow: UserSettings, usedGhost: Boolean) {
        val frames = mutableListOf<Pair<Bitmap, Float>>()
        try {
            val step = cam.currentExposureStep().coerceAtLeast(0.1f)
            val evStops = listOf(-1f, 0f, 1f)
            for (ev in evStops) {
                cam.setExposureCompensationIndex((ev / step).roundToInt())
                delay(160)
                val bytes = captureBytesSuspend(cam) ?: continue
                val bmp = withContext(Dispatchers.IO) { BitmapUtils.decodeDownscaledFromBytes(bytes, 2048) }
                if (bmp != null) frames += bmp to ev
            }
            if (frames.isEmpty()) { showMessage("HDR capture failed"); return }
            var merged = withContext(Dispatchers.Default) { NightHdrMerger.mergeHdr(frames) }
            frames.forEach { if (it.first !== merged) BitmapUtils.recycleQuietly(it.first) }
            frames.clear()
            val light = lightParams(settingsNow)
            val graded = withContext(Dispatchers.Default) {
                ColorGradeProcessor.applyStyle(merged, settingsNow.style, settingsNow.styleIntensity, light.shadowLift, light.highlightRecovery, light.gamma)
            }
            if (graded !== merged) BitmapUtils.recycleQuietly(merged)
            val uri = withContext(Dispatchers.IO) { mediaRepository.saveBitmapToMediaStore(graded) }
            BitmapUtils.recycleQuietly(graded)
            if (uri == null) { showMessage("Could not save photo"); return }
            onPhotoSaved(uri, usedGhost, settingsNow)
        } finally {
            frames.forEach { BitmapUtils.recycleQuietly(it.first) }
            cam.setExposureCompensationIndex(0)
            _exposureStops.value = 0f
        }
    }

    private suspend fun captureDocumentPhoto(cam: CameraController) {
        val bytes = captureBytesSuspend(cam) ?: run { showMessage("Photo capture failed"); return }
        val uri = withContext(Dispatchers.IO) { mediaRepository.saveBytes(bytes) }
        if (uri == null) { showMessage("Could not save photo"); return }
        _lastCaptureUri.value = uri
        refreshThumbnail(uri)
        val preview = withContext(Dispatchers.IO) { BitmapUtils.decodeDownscaledFromBytes(bytes, 1600) }
        if (preview != null) {
            val quad = withContext(Dispatchers.Default) { DocumentScanner.detectDocumentQuad(preview) }
            val previous = _documentSession.value
            _documentSession.value = DocumentSession(sourceUri = uri, preview = preview, quad = quad)
            recycleDelayed(previous.preview)
            recycleDelayed(previous.warped)
            showMessage(if (quad != null) "Document detected — tap Extract text" else "No document edges found — you can still extract text")
        }
        // Document flow intentionally continues on the original full-res file via uri.
    }

    private suspend fun onPhotoSaved(uri: Uri, usedGhost: Boolean, settingsNow: UserSettings) {
        _lastCaptureUri.value = uri
        refreshThumbnail(uri)
        if (usedGhost && settingsNow.compareAfterCapture) _showCompare.value = true
        if (settingsNow.qualityWarningEnabled) {
            val bmp = withContext(Dispatchers.IO) {
                BitmapUtils.decodeDownscaledFromUri(getApplication(), uri, 1024)
            }
            if (bmp != null) {
                val quality = withContext(Dispatchers.Default) { QualityChecker.check(bmp) }
                BitmapUtils.recycleQuietly(bmp)
                if (quality.isBlurry || quality.eyesClosed) {
                    _qualityWarning.value = quality
                }
            }
        }
    }

    fun dismissQualityWarning() { _qualityWarning.value = null }

    fun deleteLastCaptureAndRetake() {
        val uri = _lastCaptureUri.value
        viewModelScope.launch {
            if (uri != null) withContext(Dispatchers.IO) { mediaRepository.delete(uri) }
            _qualityWarning.value = null
            _lastCaptureUri.value = null
            refreshThumbnail()
            showMessage("Flawed photo deleted — retake when ready")
        }
    }

    fun dismissCompare() { _showCompare.value = false }

    private suspend fun captureBytesSuspend(cam: CameraController): ByteArray? =
        suspendCancellableCoroutine { cont ->
            cam.captureBytes { bytes -> if (cont.isActive) cont.resume(bytes) }
        }

    private suspend fun captureToUriSuspend(cam: CameraController, uri: Uri): Boolean =
        suspendCancellableCoroutine { cont ->
            cam.captureToUri(uri) { ok -> if (cont.isActive) cont.resume(ok) }
        }

    private fun applyPortraitBlurTo(bitmap: Bitmap, intensity: Float): Bitmap {
        val small = BitmapUtils.scaleToMaxDimension(bitmap, 1024)
        val ownsSmall = small !== bitmap
        return try {
            val faces = kotlinx.coroutines.runBlocking { QualityChecker.detectFaces(small) }
            val box = faces.faceBox?.let {
                QualityChecker.scaledFaceBox(it, small.width, small.height, bitmap.width, bitmap.height)
            }
            PortraitBlur.apply(bitmap, intensity, box)
        } finally {
            if (ownsSmall) BitmapUtils.recycleQuietly(small)
        }
    }

    private fun applySelfieSmoothing(bitmap: Bitmap): Bitmap {
        // Subtle whole-frame smoothing (skin-weighted masking needs segmentation; keep it honest
        // and gentle). Blurred copy at low alpha — texture survives, noise/grain softens.
        val blurred = BitmapUtils.blurredCopy(bitmap, 0.25f)
        val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(bitmap, 0f, 0f, Paint())
        val paint = Paint().apply { alpha = 52 } // ≈20% blend
        canvas.drawBitmap(blurred, 0f, 0f, paint)
        BitmapUtils.recycleQuietly(blurred)
        return out
    }

    suspend fun refreshThumbnail(preferredUri: Uri? = null) {
        val uri = preferredUri ?: withContext(Dispatchers.IO) { mediaRepository.queryLatestHeroCameraPhotoUri() }
            ?: return
        _lastCaptureUri.value = uri
        val thumb = withContext(Dispatchers.IO) { mediaRepository.loadThumbnail(uri, 240) } ?: return
        val previous = _lastThumbnail.value
        _lastThumbnail.value = thumb
        recycleDelayed(previous)
    }

    private fun recycleDelayed(bitmap: Bitmap?) {
        if (bitmap == null) return
        viewModelScope.launch {
            delay(600)
            BitmapUtils.recycleQuietly(bitmap)
        }
    }

    // ---- Video --------------------------------------------------------------

    fun toggleRecording() {
        if (_isRecording.value) stopRecording() else startRecording()
    }

    fun startRecording() {
        val cam = controller ?: run { showMessage("Camera not ready"); return }
        if (_isRecording.value) return
        _isRecording.value = true
        _isRecordingPaused.value = false
        _recordingSeconds.value = 0
        recordingTimerJob?.cancel()
        recordingTimerJob = viewModelScope.launch {
            var elapsed = 0L
            while (_isRecording.value) {
                delay(500)
                if (!_isRecordingPaused.value) elapsed++
                _recordingSeconds.value = elapsed
            }
        }
        cam.startRecording(withAudio = settings.value.videoAudioEnabled && audioPermissionGranted) { uri, error ->
            _isRecording.value = false
            _isRecordingPaused.value = false
            _recordingSeconds.value = 0
            recordingTimerJob?.cancel()
            if (error != null) {
                Log.e(TAG, "Recording failed", error)
                showMessage("Recording failed")
            } else if (uri != null) {
                _lastCaptureUri.value = uri
                showMessage("Video saved")
            }
        }
    }

    fun pauseRecording() {
        if (!_isRecording.value) return
        controller?.pauseRecording()
        _isRecordingPaused.value = true
    }

    fun resumeRecording() {
        if (!_isRecording.value) return
        controller?.resumeRecording()
        _isRecordingPaused.value = false
    }

    fun stopRecording() {
        _isRecording.value = false
        _isRecordingPaused.value = false
        recordingTimerJob?.cancel()
        _recordingSeconds.value = 0
        controller?.stopRecording()
    }

    // ---- Panorama -----------------------------------------------------------

    fun startPano() {
        panoFrames.forEach { BitmapUtils.recycleQuietly(it.bitmap) }
        panoFrames.clear()
        val yaw = _level.value.yawDegrees
        _pano.value = PanoUiState(isActive = true, framesCount = 0, startYawDegrees = yaw, lastCaptureYawDegrees = yaw)
    }

    private suspend fun capturePanoFrame() {
        val cam = controller ?: return
        val bytes = captureBytesSuspend(cam) ?: run { showMessage("Panorama frame failed"); return }
        val bmp = withContext(Dispatchers.IO) { BitmapUtils.decodeDownscaledFromBytes(bytes, PanoramaStitcher.FRAME_MAX_DIMENSION) }
            ?: run { showMessage("Panorama frame failed"); return }
        val state = _pano.value
        panoFrames += PanoFrame(bmp, SphereStitcher.normaliseYaw(_level.value.yawDegrees - state.startYawDegrees))
        _pano.value = state.copy(
            framesCount = panoFrames.size,
            lastCaptureYawDegrees = _level.value.yawDegrees
        )
    }

    fun finishPano() {
        if (panoFrames.size < 2) { showMessage("Capture at least two frames"); return }
        val frames = panoFrames.toList()
        panoFrames.clear()
        _pano.value = _pano.value.copy(isStitching = true)
        viewModelScope.launch {
            val stitched = withContext(Dispatchers.Default) { PanoramaStitcher.stitch(frames) }
            frames.forEach { BitmapUtils.recycleQuietly(it.bitmap) }
            if (stitched == null) {
                _pano.value = PanoUiState()
                startPano()
                showMessage("Panorama stitching failed")
                return@launch
            }
            val uri = withContext(Dispatchers.IO) { mediaRepository.saveBitmapToMediaStore(stitched, "PANO_${System.currentTimeMillis()}.jpg") }
            BitmapUtils.recycleQuietly(stitched)
            _pano.value = PanoUiState()
            if (_mode.value == CameraMode.PANO) startPano()
            if (uri != null) {
                _lastCaptureUri.value = uri
                refreshThumbnail(uri)
                showMessage("Panorama saved")
            } else showMessage("Could not save panorama")
        }
    }

    fun cancelPano() {
        panoFrames.forEach { BitmapUtils.recycleQuietly(it.bitmap) }
        panoFrames.clear()
        _pano.value = PanoUiState()
    }

    // ---- 360° ---------------------------------------------------------------

    fun startSphere() {
        sphereFrames.forEach { BitmapUtils.recycleQuietly(it.bitmap) }
        sphereFrames.clear()
        _sphere.value = SphereUiState(
            isActive = true,
            startYawDegrees = _level.value.yawDegrees,
            startPitchDegrees = _level.value.pitchDegrees
        )
    }

    private suspend fun captureSphereFrame() {
        val cam = controller ?: return
        _sphere.value.currentTarget ?: run { showMessage("All 360° targets captured"); return }
        val bytes = captureBytesSuspend(cam) ?: run { showMessage("360° frame failed"); return }
        val bmp = withContext(Dispatchers.IO) { BitmapUtils.decodeDownscaledFromBytes(bytes, SphereStitcher.FRAME_MAX_DIMENSION) }
            ?: run { showMessage("360° frame failed"); return }
        val yawRel = SphereStitcher.normaliseYaw(_level.value.yawDegrees - _sphere.value.startYawDegrees)
        val pitchRel = _level.value.pitchDegrees - _sphere.value.startPitchDegrees
        sphereFrames += SphereFrame(bmp, yawRel, pitchRel)
        _sphere.value = _sphere.value.copy(
            framesCount = sphereFrames.size,
            currentTargetIndex = (_sphere.value.currentTargetIndex + 1).coerceAtMost(SphereStitcher.targets().size)
        )
        if (_sphere.value.currentTargetIndex >= SphereStitcher.targets().size) {
            showMessage("All targets captured — tap Finish to stitch")
        }
    }

    fun finishSphere() {
        if (sphereFrames.isEmpty()) { showMessage("Capture at least one 360° frame"); return }
        val frames = sphereFrames.toList()
        sphereFrames.clear()
        _sphere.value = _sphere.value.copy(isStitching = true)
        viewModelScope.launch {
            val stitched = withContext(Dispatchers.Default) { SphereStitcher.stitch(frames) }
            frames.forEach { BitmapUtils.recycleQuietly(it.bitmap) }
            if (stitched == null) {
                _sphere.value = SphereUiState()
                startSphere()
                showMessage("360° stitching failed")
                return@launch
            }
            val uri = withContext(Dispatchers.IO) { mediaRepository.saveBitmapToMediaStore(stitched, "SPHERE_${System.currentTimeMillis()}.jpg") }
            BitmapUtils.recycleQuietly(stitched)
            _sphere.value = SphereUiState()
            if (_mode.value == CameraMode.SPHERE) startSphere()
            if (uri != null) {
                _lastCaptureUri.value = uri
                refreshThumbnail(uri)
                showMessage("360° photo saved — open it from the gallery viewer")
            } else showMessage("Could not save 360° photo")
        }
    }

    fun cancelSphere() {
        sphereFrames.forEach { BitmapUtils.recycleQuietly(it.bitmap) }
        sphereFrames.clear()
        _sphere.value = SphereUiState()
    }

    fun openSphereViewerForLastCapture(): Boolean = _lastCaptureUri.value != null

    // ---- Enhance editor -----------------------------------------------------

    fun startEnhanceSession(uri: Uri) {
        viewModelScope.launch {
            val preview = withContext(Dispatchers.IO) {
                BitmapUtils.decodeDownscaledFromUri(getApplication(), uri, EnhancePipeline.PREVIEW_DIMENSION)
            }
            if (preview == null) { showMessage("Could not open that photo"); return@launch }
            enhanceFaceBoxPreview = withContext(Dispatchers.Default) {
                val small = BitmapUtils.scaleToMaxDimension(preview, 1024)
                val owns = small !== preview
                try {
                    val faces = kotlinx.coroutines.runBlocking { QualityChecker.detectFaces(small) }
                    faces.faceBox?.let {
                        QualityChecker.scaledFaceBox(it, small.width, small.height, preview.width, preview.height)
                    }
                } finally {
                    if (owns) BitmapUtils.recycleQuietly(small)
                }
            }
            val previous = _enhanceSession.value
            _enhanceSession.value = EnhanceSession(
                sourceUri = uri,
                originalPreview = preview,
                strength = previous.strength,
                portraitBlur = previous.portraitBlur
            )
            recycleDelayed(previous.originalPreview)
            recycleDelayed(previous.enhancedPreview)
        }
    }

    fun updateEnhancePreview(strength: Float, portraitBlurAmount: Float) {
        val session = _enhanceSession.value
        val original = session.originalPreview ?: return
        _enhanceSession.value = session.copy(
            strength = strength.coerceIn(0f, 1f),
            portraitBlur = portraitBlurAmount.coerceIn(0f, 1f),
            isProcessing = true
        )
        enhancePreviewJob?.cancel()
        enhancePreviewJob = viewModelScope.launch {
            delay(180) // debounce slider movement
            val enhanced = withContext(Dispatchers.Default) {
                var bmp = EnhancePipeline.enhance(original, strength)
                if (portraitBlurAmount > 0.01f) {
                    val blurred = PortraitBlur.apply(bmp, portraitBlurAmount, enhanceFaceBoxPreview)
                    if (blurred !== bmp) BitmapUtils.recycleQuietly(bmp)
                    bmp = blurred
                }
                bmp
            }
            val current = _enhanceSession.value
            if (current.originalPreview === original) {
                val oldEnhanced = current.enhancedPreview
                _enhanceSession.value = current.copy(
                    enhancedPreview = enhanced,
                    isProcessing = false,
                    hasEnhancedPreview = true
                )
                recycleDelayed(oldEnhanced)
            } else {
                BitmapUtils.recycleQuietly(enhanced)
            }
        }
    }

    fun saveEnhancedPhoto() {
        val session = _enhanceSession.value
        val uri = session.sourceUri ?: return
        if (session.isProcessing) return
        _enhanceSession.value = session.copy(isProcessing = true)
        viewModelScope.launch {
            val full = withContext(Dispatchers.IO) {
                BitmapUtils.decodeDownscaledFromUri(getApplication(), uri, EnhancePipeline.MAX_OUTPUT_DIMENSION)
            }
            if (full == null) {
                _enhanceSession.value = _enhanceSession.value.copy(isProcessing = false)
                showMessage("Could not open the original photo")
                return@launch
            }
            var out = withContext(Dispatchers.Default) { EnhancePipeline.enhance(full, session.strength) }
            if (session.portraitBlur > 0.01f) {
                val box = enhanceFaceBoxPreview?.let { previewBox ->
                    val originalPreview = _enhanceSession.value.originalPreview
                    if (originalPreview != null) {
                        QualityChecker.scaledFaceBox(
                            previewBox, originalPreview.width, originalPreview.height, out.width, out.height
                        )
                    } else null
                }
                val blurred = withContext(Dispatchers.Default) { PortraitBlur.apply(out, session.portraitBlur, box) }
                if (blurred !== out) BitmapUtils.recycleQuietly(out)
                out = blurred
            }
            BitmapUtils.recycleQuietly(full)
            val newUri = withContext(Dispatchers.IO) { mediaRepository.saveBitmapToMediaStore(out) }
            BitmapUtils.recycleQuietly(out)
            _enhanceSession.value = _enhanceSession.value.copy(isProcessing = false)
            if (newUri != null) {
                _lastCaptureUri.value = newUri
                refreshThumbnail(newUri)
                showMessage("Enhanced photo saved")
            } else showMessage("Could not save enhanced photo")
        }
    }

    fun closeEnhanceEditor() {
        enhancePreviewJob?.cancel()
        val session = _enhanceSession.value
        _enhanceSession.value = EnhanceSession(strength = session.strength, portraitBlur = session.portraitBlur)
        recycleDelayed(session.originalPreview)
        recycleDelayed(session.enhancedPreview)
        enhanceFaceBoxPreview = null
    }

    // ---- Document -----------------------------------------------------------

    fun extractDocumentText() {
        val session = _documentSession.value
        val preview = session.preview ?: return
        _documentSession.value = session.copy(isProcessing = true)
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                val quad = session.quad
                val warped = if (quad != null) DocumentScanner.perspectiveWarp(preview, quad)
                    else preview.copy(Bitmap.Config.ARGB_8888, true)
                val enhanced = DocumentScanner.enhanceDocument(warped)
                if (enhanced !== warped) BitmapUtils.recycleQuietly(warped)
                enhanced
            }
            val text = DocumentScanner.recognizeText(result)
            val previousWarped = _documentSession.value.warped
            _documentSession.value = _documentSession.value.copy(
                warped = result, ocrText = text, isProcessing = false
            )
            recycleDelayed(previousWarped)
            if (text.isBlank()) showMessage("No text recognised — try a straighter, brighter shot")
        }
    }

    fun saveDocumentScan() {
        val warped = _documentSession.value.warped ?: return
        viewModelScope.launch {
            val uri = withContext(Dispatchers.IO) {
                mediaRepository.saveBitmapToMediaStore(warped, "DOC_${System.currentTimeMillis()}.jpg")
            }
            if (uri != null) {
                _lastCaptureUri.value = uri
                refreshThumbnail(uri)
                showMessage("Document saved")
            } else showMessage("Could not save document")
        }
    }

    fun closeDocumentSession() {
        val session = _documentSession.value
        _documentSession.value = DocumentSession()
        recycleDelayed(session.preview)
        recycleDelayed(session.warped)
    }

    override fun onCleared() {
        captureJob?.cancel()
        burstJob?.cancel()
        recordingTimerJob?.cancel()
        super.onCleared()
    }

    // Kept for readability at call-sites that scale a face box.
    @Suppress("unused")
    private fun absDiff(a: Float, b: Float) = abs(a - b)
}
