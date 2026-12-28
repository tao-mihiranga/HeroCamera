package com.herocamera.app.ui

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PointF
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview.SurfaceProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.FlipCameraAndroid
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.herocamera.app.VolumeShutterBus
import com.herocamera.app.camera.CameraController
import com.herocamera.app.camera.GlCameraPreviewView
import com.herocamera.app.camera.GlGradeState
import com.herocamera.app.camera.PhotographicStyle
import com.herocamera.app.data.UserSettings
import com.herocamera.app.domain.AspectChoice
import com.herocamera.app.domain.CameraMode
import com.herocamera.app.domain.OverlayBlend
import com.herocamera.app.domain.ProSettings
import com.herocamera.app.ui.components.EnhanceEditor
import com.herocamera.app.ui.components.FocusIndicator
import com.herocamera.app.ui.components.GhostOverlay
import com.herocamera.app.ui.components.GridOverlay
import com.herocamera.app.ui.components.LevelIndicator
import com.herocamera.app.ui.components.ModeSelector
import com.herocamera.app.ui.components.PillChip
import com.herocamera.app.ui.components.RoundIconButton
import com.herocamera.app.ui.components.ShutterButton
import com.herocamera.app.ui.components.ToolbarIcon
import com.herocamera.app.ui.components.ZoomPills
import kotlinx.coroutines.delay

private fun findLifecycleOwner(context: Context): LifecycleOwner {
    var current: Context? = context
    while (current != null) {
        if (current is LifecycleOwner) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return context as LifecycleOwner
}

private data class FocusUiPoint(val point: Offset, val locked: Boolean, val id: Long)

@Composable
fun HeroCameraScreen(vm: CameraViewModel = viewModel()) {
    val context = LocalContext.current
    val lifecycleOwner = remember(context) { findLifecycleOwner(context) }
    val controller = remember { CameraController(context.applicationContext, lifecycleOwner) }
    val capabilities = remember(controller) { controller.capabilities }

    var hasCameraPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var hasAudioPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var permissionDeniedOnce by remember { mutableStateOf(false) }
    var audioRequested by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasCameraPermission = results[Manifest.permission.CAMERA] == true
        permissionDeniedOnce = !hasCameraPermission
    }
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasAudioPermission = results[Manifest.permission.RECORD_AUDIO] == true
    }

    DisposableEffect(controller, lifecycleOwner) {
        vm.attach(controller)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    hasCameraPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                    hasAudioPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    controller.startSensors()
                }
                Lifecycle.Event.ON_PAUSE -> controller.stopSensors()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        controller.startSensors()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.release()
        }
    }

    val settings by vm.settings.collectAsState()
    val mode by vm.mode.collectAsState()
    val isFront by vm.isFrontCamera.collectAsState()
    val selectedLensId by vm.selectedLensId.collectAsState()
    val flashMode by vm.flashMode.collectAsState()
    val torchOn by vm.torchOn.collectAsState()
    val timerSeconds by vm.timerSeconds.collectAsState()
    val isCapturing by vm.isCapturing.collectAsState()
    val isRecording by vm.isRecording.collectAsState()
    val isPaused by vm.isRecordingPaused.collectAsState()
    val lastThumbnail by vm.lastThumbnail.collectAsState()
    val lastCaptureUri by vm.lastCaptureUri.collectAsState()
    val ghost by vm.ghost.collectAsState()
    val proSettings by vm.proSettings.collectAsState()
    val portraitBlur by vm.portraitBlurIntensity.collectAsState()
    val focusLocked by vm.focusLocked.collectAsState()
    val exposureStops by vm.exposureStops.collectAsState()
    val zoomRatio by vm.zoomRatio.collectAsState()

    LaunchedEffect(hasAudioPermission) { vm.audioPermissionGranted = hasAudioPermission }
    LaunchedEffect(mode) {
        if (mode == CameraMode.VIDEO && !hasAudioPermission && !audioRequested) {
            audioRequested = true
            audioPermissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        }
    }
    LaunchedEffect(mode) {
        VolumeShutterBus.trigger.collect {
            if (mode == CameraMode.VIDEO) vm.toggleRecording() else vm.captureSingle()
        }
    }

    var pickPurpose by remember { mutableStateOf("ghost") }
    val ghostPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            if (pickPurpose == "ghost") vm.loadGhostUri(uri) else vm.startEnhanceSession(uri)
        }
    }
    fun launchPicker(purpose: String) {
        pickPurpose = purpose
        ghostPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    var showSettings by remember { mutableStateOf(false) }
    var showProSheet by remember { mutableStateOf(false) }
    var showSphereViewer by remember { mutableStateOf(false) }
    var focusPoint by remember { mutableStateOf<FocusUiPoint?>(null) }
    var localStyleIntensity by remember(settings.style) { mutableFloatStateOf(settings.styleIntensity) }
    val styleDragTotal = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(focusPoint?.id, focusPoint?.locked) {
        val focus = focusPoint ?: return@LaunchedEffect
        if (!focus.locked) {
            delay(2_500)
            if (focusPoint?.id == focus.id) focusPoint = null
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!hasCameraPermission) {
            PermissionRationale(
                deniedOnce = permissionDeniedOnce,
                onGrant = { cameraPermissionLauncher.launch(arrayOf(Manifest.permission.CAMERA)) },
                onOpenSettings = {
                    val intent = Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                    context.startActivity(intent)
                }
            )
        } else if (capabilities.backLenses.isEmpty() && capabilities.frontLenses.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No camera found on this device.", color = Color.White)
            }
        } else {

        val aspect = settings.aspectChoice
        CameraPreviewHost(
            controller = controller,
            vm = vm,
            isFront = isFront,
            lensId = if (isFront) null else selectedLensId,
            aspect = aspect,
            includeVideo = mode == CameraMode.VIDEO,
            includeAnalysis = mode in listOf(CameraMode.PHOTO, CameraMode.PORTRAIT, CameraMode.DOCUMENT, CameraMode.NIGHT, CameraMode.PRO, CameraMode.SELFIE),
            proSettings = proSettings,
            minimizeLatency = mode == CameraMode.NIGHT,
            modifier = Modifier.fillMaxSize()
        )

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val screenW = maxWidth
            val screenH = maxHeight
            val desiredH = screenW / aspect.widthOverHeight
            val barHeight = ((screenH - desiredH) / 2).coerceAtLeast(0.dp)
            if (barHeight > 0.dp) {
                Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(barHeight).background(Color.Black))
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(barHeight).background(Color.Black))
            } else {
                Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(110.dp)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent))))
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(150.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))))
            }

            // ---- Active frame (aspect-correct area) -------------------------------
            Box(
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .aspectRatio(aspect.widthOverHeight)
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val frameWpx = constraints.maxWidth
                    val frameHpx = constraints.maxHeight
                    val density = LocalDensity.current
                    val styleSwipeEnabled = mode in listOf(CameraMode.PHOTO, CameraMode.PORTRAIT, CameraMode.NIGHT, CameraMode.PRO, CameraMode.SELFIE)

                    if (styleSwipeEnabled) {
                        Box(
                            Modifier.fillMaxSize().pointerInput(settings.style) {
                                val threshold = size.width * 0.18f
                                detectHorizontalDragGestures(
                                    onDragStart = { styleDragTotal.floatValue = 0f },
                                    onHorizontalDrag = { change, dragAmount ->
                                        styleDragTotal.floatValue += dragAmount
                                        change.consume()
                                    },
                                    onDragEnd = {
                                        val styles = PhotographicStyle.entries
                                        val index = styles.indexOf(settings.style)
                                        val total = styleDragTotal.floatValue
                                        if (total < -threshold) {
                                            vm.setStyle(styles[(index + 1) % styles.size])
                                        } else if (total > threshold) {
                                            vm.setStyle(styles[(index - 1 + styles.size) % styles.size])
                                        }
                                        styleDragTotal.floatValue = 0f
                                    }
                                )
                            }
                        )
                    }

                    Box(
                        Modifier.fillMaxSize().pointerInput(Unit) {
                            detectTransformGestures { _, _, zoom, _ ->
                                if (zoom != 1f) vm.zoomByFactor(zoom)
                            }
                        }
                    )

                    Box(
                        Modifier.fillMaxSize().pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { offset ->
                                    focusPoint = FocusUiPoint(offset, locked = false, id = System.nanoTime())
                                    vm.tapToFocus(PointF(offset.x, offset.y), frameWpx, frameHpx, lock = false)
                                },
                                onLongPress = { offset ->
                                    focusPoint = FocusUiPoint(offset, locked = true, id = System.nanoTime())
                                    vm.tapToFocus(PointF(offset.x, offset.y), frameWpx, frameHpx, lock = true)
                                }
                            )
                        }
                    )

                    if (ghost.isActive) {
                        GhostOverlay(
                            ghost = ghost,
                            opacity = settings.ghostOpacity,
                            onTransform = vm::transformGhost,
                            onSplitChange = vm::setGhostSplit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    GridHost(vm = vm, gridType = settings.gridType)

                    DocumentQuadOverlay(vm = vm)

                    LevelHost(vm = vm)

                    if (mode == CameraMode.PANO) {
                        PanoGuidance(vm = vm, modifier = Modifier.align(Alignment.TopCenter).padding(top = 54.dp))
                    }
                    if (mode == CameraMode.SPHERE) {
                        SphereGuidance(vm = vm, modifier = Modifier.fillMaxSize())
                    }

                    val focus = focusPoint
                    if (focus != null) {
                        val xDp = with(density) { (focus.point.x / density.density).dp } - 30.dp
                        val yDp = with(density) { (focus.point.y / density.density).dp } - 56.dp
                        FocusIndicator(
                            locked = focus.locked,
                            exposureStops = exposureStops,
                            onExposureChange = { vm.setExposureStops(it) },
                            modifier = Modifier.align(Alignment.TopStart).padding(start = xDp.coerceAtLeast(0.dp), top = yDp.coerceAtLeast(0.dp))
                        )
                    }
                    if (focusLocked) {
                        Box(Modifier.align(Alignment.TopCenter).padding(top = 8.dp)) {
                            PillChip("AE/AF locked — tap to unlock", selected = true) {
                                vm.resetFocus()
                                focusPoint = null
                            }
                        }
                    }
                }
            }

            // ---- Top toolbar -------------------------------------------------------
            TopToolbar(
                vm = vm,
                settings = settings,
                mode = mode,
                isFront = isFront,
                flashMode = flashMode,
                torchOn = torchOn,
                timerSeconds = timerSeconds,
                ghostActive = ghost.isActive,
                onSettings = { showSettings = true },
                onPickGhost = { launchPicker("ghost") },
                onOpenPro = { showProSheet = true },
                modifier = Modifier.align(Alignment.TopCenter)
            )

            RecordingBadgeHost(vm = vm, modifier = Modifier.align(Alignment.TopCenter).padding(top = 96.dp))
            MessageBannerHost(vm = vm, modifier = Modifier.align(Alignment.TopCenter).padding(top = 132.dp))

            TimerCountdownHost(vm = vm)

            // ---- Bottom controls ---------------------------------------------------
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DocumentPanelHost(vm = vm)

                QualityBannerHost(vm = vm)

                if (ghost.isActive) {
                    GhostControlBar(vm = vm, settings = settings)
                }

                if (mode in listOf(CameraMode.PHOTO, CameraMode.PORTRAIT, CameraMode.NIGHT, CameraMode.PRO, CameraMode.SELFIE)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)
                        ) {
                            items(PhotographicStyle.entries) { style ->
                                PillChip(style.label, settings.style == style) { vm.setStyle(style) }
                            }
                        }
                        if (settings.style != PhotographicStyle.STANDARD) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(settings.style.label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                Slider(
                                    value = localStyleIntensity,
                                    onValueChange = { localStyleIntensity = it },
                                    onValueChangeFinished = { vm.setStyleIntensity(localStyleIntensity) },
                                    valueRange = 0f..1f,
                                    modifier = Modifier.width(150.dp)
                                )
                                Text("${(localStyleIntensity * 100).toInt()}%", color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
                            }
                        }
                    }
                }

                if (!isFront && mode !in listOf(CameraMode.PANO, CameraMode.SPHERE, CameraMode.DOCUMENT)) {
                    ZoomPills(
                        lenses = capabilities.backLenses,
                        selectedLensId = selectedLensId,
                        currentZoom = zoomRatio,
                        onLensClick = { lens -> vm.selectLens(lens.cameraId, lens.zoomRelativeToMain.coerceAtLeast(1f)) }
                    )
                }

                if (mode == CameraMode.PORTRAIT) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Bokeh", color = Color.White, fontSize = 12.sp)
                        Slider(
                            value = portraitBlur,
                            onValueChange = { vm.setPortraitBlurIntensity(it) },
                            valueRange = 0f..1f,
                            modifier = Modifier.width(150.dp)
                        )
                        Text("${(portraitBlur * 100).toInt()}%", color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
                    }
                }

                if (mode == CameraMode.NIGHT) {
                    Text("Night: keep steady — stacking 4 frames", color = Color(0xFFFACC15), fontSize = 12.sp)
                }

                if (mode == CameraMode.VIDEO) {
                    VideoVariantRow(vm = vm)
                }

                ModeSelector(modes = CameraMode.entries, selected = mode, onSelect = vm::setMode)

                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GalleryThumb(
                        thumbnail = lastThumbnail,
                        onClick = {
                            val uri = lastCaptureUri
                            if (uri != null) vm.startEnhanceSession(uri) else launchPicker("edit")
                        }
                    )
                    Spacer(Modifier.weight(1f))
                    ShutterButton(
                        isVideoMode = mode == CameraMode.VIDEO,
                        isRecording = isRecording,
                        enabled = !isCapturing,
                        onSingleClick = {
                            if (mode == CameraMode.VIDEO) vm.toggleRecording() else vm.captureSingle()
                        },
                        onBurstStart = { vm.startBurst() },
                        onBurstEnd = { vm.stopBurst() }
                    )
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.width(60.dp), contentAlignment = Alignment.Center) {
                        if (isRecording && mode == CameraMode.VIDEO) {
                            RoundIconButton(
                                contentDescription = if (isPaused) "Resume recording" else "Pause recording",
                                onClick = { if (isPaused) vm.resumeRecording() else vm.pauseRecording() },
                                selected = isPaused
                            ) {
                                Icon(
                                    if (isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                    contentDescription = null,
                                    tint = if (isPaused) Color.Black else Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        } else {
                            RoundIconButton(
                                contentDescription = "Open 360 viewer",
                                onClick = { showSphereViewer = true },
                                enabled = lastCaptureUri != null
                            ) {
                                Icon(Icons.Filled.Public, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                            }
                        }
                    }
                }
            }
        }

        EnhanceOverlayHost(vm = vm)

        CompareDialog(vm = vm)
        DocumentResultDialog(vm = vm)

        if (showSettings) SettingsSheet(vm = vm, onDismiss = { showSettings = false })
        if (showProSheet) ProSettingsSheet(vm = vm, onDismiss = { showProSheet = false })
        if (showSphereViewer) SphereViewerDialog(uri = lastCaptureUri, onDismiss = { showSphereViewer = false })
        }
    }
}

@Composable
private fun CameraPreviewHost(
    controller: CameraController,
    vm: CameraViewModel,
    isFront: Boolean,
    lensId: String?,
    aspect: AspectChoice,
    includeVideo: Boolean,
    includeAnalysis: Boolean,
    proSettings: ProSettings,
    minimizeLatency: Boolean,
    modifier: Modifier = Modifier
) {
    val settings by vm.settings.collectAsState()
    val mode by vm.mode.collectAsState()
    val stats by vm.frameStats.collectAsState()
    val level by vm.level.collectAsState()

    var glView by remember { mutableStateOf<GlCameraPreviewView?>(null) }
    var glProvider by remember { mutableStateOf<SurfaceProvider?>(null) }
    var fallbackView by remember { mutableStateOf<PreviewView?>(null) }
    var useFallback by remember { mutableStateOf(false) }

    val bindKey = "$isFront|$lensId|$aspect|$includeVideo|$includeAnalysis|$proSettings|$minimizeLatency"

    LaunchedEffect(bindKey) {
        glProvider = null
        useFallback = false
        fallbackView = null
        glView = null
    }
    LaunchedEffect(bindKey, useFallback) {
        if (!useFallback) {
            delay(3_000)
            if (glProvider == null) useFallback = true
        }
    }
    LaunchedEffect(bindKey, glProvider, useFallback, fallbackView) {
        val provider = if (useFallback) fallbackView?.surfaceProvider else glProvider
        if (provider != null) {
            controller.bind(
                provider,
                CameraController.BindConfig(
                    isFrontCamera = isFront,
                    lensId = lensId,
                    aspectChoice = aspect,
                    includeVideo = includeVideo,
                    includeAnalysis = includeAnalysis,
                    proSettings = proSettings,
                    minimizeLatency = minimizeLatency
                )
            )
        }
    }

    val caps = controller.capabilities
    val sensorOrientation = if (isFront) {
        caps.frontLenses.firstOrNull()?.sensorOrientationDegrees ?: caps.sensorOrientationFrontDegrees
    } else {
        caps.backLenses.firstOrNull { it.cameraId == lensId }?.sensorOrientationDegrees ?: caps.sensorOrientationBackDegrees
    }
    val light = if (settings.lightCorrectionEnabled) LightCorrectionParams.fromStats(stats) else LightCorrectionParams.INACTIVE
    val eisActive = settings.softwareEisEnabled
    val grade = GlGradeState(
        style = settings.style,
        intensity = if (settings.style == PhotographicStyle.STANDARD) 0f else settings.styleIntensity,
        extraShadowLift = light.shadowLift,
        extraHighlightRecovery = light.highlightRecovery,
        extraGamma = light.gamma,
        eisOffsetX = if (eisActive) level.eisOffsetX else 0f,
        eisOffsetY = if (eisActive) level.eisOffsetY else 0f,
        eisZoom = if (eisActive) 1.12f else 1f,
        isFrontCamera = isFront,
        sensorOrientationDegrees = sensorOrientation,
        bufferAspect = when (aspect) {
            AspectChoice.SIXTEEN_NINE -> 16f / 9f
            AspectChoice.ONE_ONE -> 1f
            else -> 4f / 3f
        }
    )

    Box(modifier) {
        if (useFallback) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        fallbackView = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            key(bindKey) {
                AndroidView(
                    factory = { ctx ->
                        GlCameraPreviewView(ctx).apply {
                            glView = this
                            onProviderReady = { provider -> glProvider = provider }
                            onError = { useFallback = true }
                        }
                    },
                    update = { view -> view.gradeState = grade },
                    modifier = Modifier.fillMaxSize()
                )
            }
            if (glProvider == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White)
                        Text("Starting camera…", color = Color.White.copy(alpha = 0.8f), modifier = Modifier.padding(top = 10.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun TopToolbar(
    vm: CameraViewModel,
    settings: UserSettings,
    mode: CameraMode,
    isFront: Boolean,
    flashMode: Int,
    torchOn: Boolean,
    timerSeconds: Int,
    ghostActive: Boolean,
    onSettings: () -> Unit,
    onPickGhost: () -> Unit,
    onOpenPro: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 38.dp, start = 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolbarIcon(Icons.Filled.Settings, "Settings") { onSettings() }
            ToolbarIcon(
                icon = when (flashMode) {
                    ImageCapture.FLASH_MODE_ON -> Icons.Filled.FlashOn
                    ImageCapture.FLASH_MODE_AUTO -> Icons.Filled.FlashAuto
                    else -> Icons.Filled.FlashOff
                },
                description = "Flash",
                selected = flashMode != ImageCapture.FLASH_MODE_OFF
            ) { vm.cycleFlash() }
        }
        Spacer(Modifier.weight(1f))
        SceneChipHost(vm = vm)
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolbarIcon(Icons.Filled.GridOn, "Grid") {
                val grids = com.herocamera.app.domain.GridType.entries
                val next = grids[(grids.indexOf(settings.gridType) + 1) % grids.size]
                vm.setGrid(next)
            }
            ToolbarIcon(Icons.Filled.PhotoLibrary, "Ghost overlay from gallery", selected = ghostActive) { onPickGhost() }
            if (!isFront && vm.capabilities.hasFlash && mode != CameraMode.VIDEO) {
                ToolbarIcon(Icons.Filled.Lightbulb, "Torch", selected = torchOn) { vm.toggleTorch() }
            }
            ToolbarIcon(Icons.Filled.FlipCameraAndroid, "Flip camera") { vm.flipCamera() }
        }
    }

    // Secondary left cluster (timer / light correction / Pro sheet) just under the toolbar.
    Column(
        Modifier.padding(start = 12.dp, top = 92.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RoundIconButton(contentDescription = "Self timer", size = 40.dp, selected = timerSeconds > 0, onClick = {
            val options = listOf(0, 3, 5, 10)
            val next = options[(options.indexOf(timerSeconds) + 1) % options.size]
            vm.setTimerSeconds(next)
        }) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Timer, contentDescription = "Self timer", tint = if (timerSeconds > 0) Color.Black else Color.White, modifier = Modifier.size(19.dp))
                if (timerSeconds > 0) {
                    Text("$timerSeconds", color = Color.Black, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.BottomEnd))
                }
            }
        }
        ToolbarIcon(Icons.Filled.AutoAwesome, "AI light correction", selected = settings.lightCorrectionEnabled) {
            vm.setLightCorrection(!settings.lightCorrectionEnabled)
        }
        if (mode == CameraMode.PRO) {
            ToolbarIcon(Icons.Filled.Tune, "Pro controls") { onOpenPro() }
        }
    }
}

@Composable
private fun SceneChipHost(vm: CameraViewModel) {
    val scene by vm.scene.collectAsState()
    val settings by vm.settings.collectAsState()
    if (!settings.sceneOptimizerEnabled || scene.type == com.herocamera.app.domain.SceneType.AUTO) return
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.5f))
            .border(1.dp, Color.White.copy(alpha = 0.3f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text("AI · ${scene.type.label}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun GridHost(vm: CameraViewModel, gridType: com.herocamera.app.domain.GridType) {
    val level by vm.level.collectAsState()
    GridOverlay(gridType = gridType, aligned = level.isAligned, modifier = Modifier.fillMaxSize())
}

@Composable
private fun LevelHost(vm: CameraViewModel) {
    val level by vm.level.collectAsState()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        LevelIndicator(level = level)
    }
}

@Composable
private fun DocumentQuadOverlay(vm: CameraViewModel) {
    val session by vm.documentSession.collectAsState()
    val quad = session.quad ?: return
    val preview = session.preview ?: return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            fun map(p: android.graphics.PointF) = Offset(
                p.x / preview.width.coerceAtLeast(1) * size.width,
                p.y / preview.height.coerceAtLeast(1) * size.height
            )
            val pts = listOf(map(quad.topLeft), map(quad.topRight), map(quad.bottomRight), map(quad.bottomLeft))
            for (i in pts.indices) {
                drawLine(Color(0xFFFACC15), pts[i], pts[(i + 1) % pts.size], strokeWidth = 3.dp.toPx())
            }
            drawCircle(Color(0xFFFACC15), radius = 5.dp.toPx(), center = pts[0])
            drawCircle(Color(0xFFFACC15), radius = 5.dp.toPx(), center = pts[1])
            drawCircle(Color(0xFFFACC15), radius = 5.dp.toPx(), center = pts[2])
            drawCircle(Color(0xFFFACC15), radius = 5.dp.toPx(), center = pts[3])
        }
    }
}

@Composable
private fun RecordingBadgeHost(vm: CameraViewModel, modifier: Modifier = Modifier) {
    val isRecording by vm.isRecording.collectAsState()
    val seconds by vm.recordingSeconds.collectAsState()
    val paused by vm.isRecordingPaused.collectAsState()
    if (!isRecording) return
    val mm = seconds / 60; val ss = seconds % 60
    Surface(shape = RoundedCornerShape(50), color = Color.Black.copy(alpha = 0.55f), modifier = modifier) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (paused) Color(0xFFFACC15) else Color(0xFFEF4444)))
            Text(" ${if (paused) "Paused" else "REC"} %02d:%02d".format(mm, ss), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun MessageBannerHost(vm: CameraViewModel, modifier: Modifier = Modifier) {
    val message by vm.message.collectAsState()
    val text = message ?: return
    Surface(shape = RoundedCornerShape(50), color = Color.Black.copy(alpha = 0.65f), modifier = modifier) {
        Text(text, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
    }
}

@Composable
private fun TimerCountdownHost(vm: CameraViewModel) {
    val countdown by vm.timerCountdown.collectAsState()
    val value = countdown ?: return
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("$value", color = Color.White, fontSize = 84.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun GalleryThumb(thumbnail: Bitmap?, onClick: () -> Unit) {
    Box(
        Modifier.size(58.dp).clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .border(1.5.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        if (thumbnail != null) {
            Image(thumbnail.asImageBitmap(), contentDescription = "Last photo — tap to enhance", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Filled.PhotoLibrary, contentDescription = "Gallery", tint = Color.White)
        }
    }
}

@Composable
private fun GhostControlBar(vm: CameraViewModel, settings: UserSettings) {
    val ghost by vm.ghost.collectAsState()
    var opacity by remember(settings.ghostOpacity) { mutableFloatStateOf(settings.ghostOpacity) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RoundIconButton(contentDescription = "Show or hide ghost", size = 40.dp, selected = ghost.visible, onClick = { vm.toggleGhostVisible() }) {
            Icon(
                if (ghost.visible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                contentDescription = null,
                tint = if (ghost.visible) Color.Black else Color.White,
                modifier = Modifier.size(19.dp)
            )
        }
        for (blend in OverlayBlend.entries) {
            PillChip(blend.label, ghost.blend == blend) { vm.setGhostBlend(blend) }
        }
        RoundIconButton(contentDescription = if (ghost.locked) "Unlock ghost" else "Lock ghost", size = 40.dp, selected = ghost.locked, onClick = { vm.setGhostLocked(!ghost.locked) }) {
            Icon(if (ghost.locked) Icons.Filled.Lock else Icons.Filled.LockOpen, contentDescription = null, tint = if (ghost.locked) Color.Black else Color.White, modifier = Modifier.size(18.dp))
        }
        RoundIconButton(contentDescription = "Reset ghost transform", size = 40.dp, onClick = { vm.resetGhostTransform() }) {
            Icon(Icons.Filled.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
        Text("Opacity", color = Color.White, fontSize = 12.sp)
        Slider(
            value = opacity,
            onValueChange = { opacity = it },
            onValueChangeFinished = { vm.setGhostOpacity(opacity) },
            valueRange = 0f..1f,
            modifier = Modifier.width(110.dp)
        )
        Text("${(opacity * 100).toInt()}%", color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
        TextButton(onClick = { vm.clearGhost() }) { Text("Remove", color = Color.White) }
    }
}

@Composable
private fun QualityBannerHost(vm: CameraViewModel) {
    val warning by vm.qualityWarning.collectAsState()
    val quality = warning ?: return
    Surface(shape = RoundedCornerShape(14.dp), color = Color(0xFF451A03), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(quality.message.ifBlank { "Check this shot" }, color = Color(0xFFFDE68A), fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.deleteLastCaptureAndRetake() }) { Text("Retake", color = Color.White) }
            TextButton(onClick = { vm.dismissQualityWarning() }) { Text("Keep", color = Color.White.copy(alpha = 0.8f)) }
        }
    }
}

@Composable
private fun DocumentPanelHost(vm: CameraViewModel) {
    val session by vm.documentSession.collectAsState()
    if (session.preview == null || session.warped != null) return
    Surface(shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.6f), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Document scan", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    if (session.quad != null) "Edges found — extract a straightened scan with OCR" else "No edges found — OCR will use the full frame",
                    color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp
                )
            }
            if (session.isProcessing) {
                CircularProgressIndicator(Modifier.size(20.dp), color = Color(0xFF7DD3FC), strokeWidth = 2.dp)
            } else {
                TextButton(onClick = { vm.closeDocumentSession() }) { Text("Retake") }
                Button(onClick = { vm.extractDocumentText() }) { Text("Extract text") }
            }
        }
    }
}

@Composable
private fun VideoVariantRow(vm: CameraViewModel) {
    val variant by vm.videoVariant.collectAsState()
    val caps = vm.capabilities
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (v in com.herocamera.app.domain.VideoVariant.entries) {
            val unsupported = v != com.herocamera.app.domain.VideoVariant.NORMAL && !caps.supportsHighFrameRate
            PillChip(
                text = v.label + if (unsupported && v == com.herocamera.app.domain.VideoVariant.SLOW_MOTION) " (30fps)" else "",
                selected = variant == v
            ) { vm.setVideoVariant(v) }
        }
    }
}

@Composable
private fun EnhanceOverlayHost(vm: CameraViewModel) {
    val session by vm.enhanceSession.collectAsState()
    if (session.originalPreview == null) return
    EnhanceEditor(
        session = session,
        onClose = { vm.closeEnhanceEditor() },
        onPreviewChange = { strength, blur -> vm.updateEnhancePreview(strength, blur) },
        onSave = { vm.saveEnhancedPhoto() },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun PermissionRationale(deniedOnce: Boolean, onGrant: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Filled.PhotoCamera, contentDescription = null, tint = Color.White, modifier = Modifier.size(64.dp))
        Text("Camera access needed", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp))
        Text(
            "HeroCamera takes photos and records video entirely on your device. Photos go to DCIM/HeroCamera. " +
                "The gallery picker needs no permission, and microphone access is only asked for when you record video.",
            color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp)
        )
        Button(onClick = onGrant, modifier = Modifier.padding(top = 22.dp)) { Text("Allow camera") }
        if (deniedOnce) {
            TextButton(onClick = onOpenSettings, modifier = Modifier.padding(top = 8.dp)) { Text("Open system settings") }
        }
    }
}
