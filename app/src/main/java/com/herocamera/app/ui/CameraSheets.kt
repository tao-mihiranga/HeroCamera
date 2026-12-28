package com.herocamera.app.ui

import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.herocamera.app.domain.AspectChoice
import com.herocamera.app.domain.GridType
import com.herocamera.app.domain.ProSettings
import com.herocamera.app.pano.SphereStitcher
import com.herocamera.app.ui.components.PillChip
import com.herocamera.app.ui.components.SectionLabel
import com.herocamera.app.ui.components.SphereViewer
import com.herocamera.app.util.BitmapUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

@Composable
fun rememberBitmapFromUri(uri: Uri?, maxDimension: Int): Bitmap? {
    val context = LocalContext.current
    var bitmap by remember(uri, maxDimension) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri, maxDimension) {
        bitmap = if (uri == null) null else withContext(Dispatchers.IO) {
            BitmapUtils.decodeDownscaledFromUri(context, uri, maxDimension)
        }
    }
    val captured = bitmap
    DisposableEffect(captured) {
        onDispose {
            if (captured != null) {
                Handler(Looper.getMainLooper()).postDelayed({ BitmapUtils.recycleQuietly(captured) }, 700)
            }
        }
    }
    return bitmap
}

@Composable
private fun ToggleRow(label: String, description: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Color.White, fontSize = 15.sp)
            Text(description, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(vm: CameraViewModel, onDismiss: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val caps = vm.capabilities
    var ghostOpacity by remember(settings.ghostOpacity) { mutableFloatStateOf(settings.ghostOpacity) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = Color(0xFF111318)) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Close settings", tint = Color.White) }
            }

            SectionLabel("AI tools")
            ToggleRow("AI Light Correction", "Lift shadows and tame highlights from the live histogram", settings.lightCorrectionEnabled) { vm.setLightCorrection(it) }
            ToggleRow("AI Auto ISO balance", "Prefer lower ISO/grain under AE; exact ISO is a Pro-mode control", settings.aiAutoIsoEnabled) { vm.setAiAutoIso(it) }
            ToggleRow("Software stabiliser (EIS)", "Gyro-crop steadies the viewfinder on phones without OIS", settings.softwareEisEnabled) { vm.setSoftwareEis(it) }
            ToggleRow("AI Scene Optimizer", "Detect food, sky, night and more; subtly tune the look", settings.sceneOptimizerEnabled) { vm.setSceneOptimizer(it) }
            ToggleRow("Auto HDR fallback", "Photo mode brackets −1/0/+1 EV and merges (no vendor extension needed)", settings.autoHdrEnabled) { vm.setAutoHdr(it) }
            ToggleRow("Auto Enhance after capture", "Run the enhance pipeline on every photo (slower, capped resolution)", settings.autoEnhanceAfterCapture) { vm.setAutoEnhance(it) }
            ToggleRow("Blur / blink warnings", "Warn after capture when a shot is blurry or eyes are closed", settings.qualityWarningEnabled) { vm.setQualityWarning(it) }

            SectionLabel("Composition")
            Text("Grid", color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (g in GridType.entries) PillChip(g.label, settings.gridType == g) { vm.setGrid(g) }
            }
            Text("Aspect ratio", color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (a in AspectChoice.entries) PillChip(a.label, settings.aspectChoice == a) { vm.setAspect(a) }
            }

            SectionLabel("Ghost overlay & selfie")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Default ghost opacity", color = Color.White, fontSize = 14.sp)
                Text("${(ghostOpacity * 100).toInt()}%", color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp)
            }
            Slider(
                value = ghostOpacity,
                onValueChange = { ghostOpacity = it },
                onValueChangeFinished = { vm.setGhostOpacity(ghostOpacity) },
                valueRange = 0f..1f
            )
            ToggleRow("Compare after ghost capture", "Show reference and new photo side by side after shooting", settings.compareAfterCapture) { vm.setCompareAfter(it) }
            ToggleRow("Mirror saved selfies", "Save front-camera photos mirrored, like the preview", settings.mirrorSelfieEnabled) { vm.setMirrorSelfie(it) }

            SectionLabel("Video")
            ToggleRow("Record audio", "Microphone permission is asked the first time you open Video", settings.videoAudioEnabled) { vm.setVideoAudio(it) }
            Text(
                "Video is capped at the highest quality this device offers up to 1080p (Galaxy M13 safe).",
                color = Color.White.copy(alpha = 0.55f), fontSize = 12.sp
            )

            SectionLabel("This device")
            Text(caps.deviceSummary, color = Color.White, fontSize = 14.sp)
            Text("Hardware level: ${caps.hardwareLevel} · Max video: ${caps.maxVideoWidth}×${caps.maxVideoHeight} @ ${caps.maxFpsUpperBound} fps", color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
            Text(
                "Max photo: ${caps.maxPhotoWidth}×${caps.maxPhotoHeight} · Flash: ${if (caps.hasFlash) "yes" else "no"} · RAW: ${if (caps.supportsRaw) "yes" else "no"} · OIS: ${if (caps.supportsOpticalStabilisation) "yes" else "no"}",
                color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp
            )
            Text(
                "Manual ISO: ${if (caps.supportsManualSensorSensitivity) "${caps.isoMin}–${caps.isoMax}" else "unsupported"} · Manual shutter: ${if (caps.supportsManualExposureTime) "supported" else "unsupported"} · Manual focus: ${if (caps.supportsManualFocus) "supported" else "unsupported"}",
                color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp
            )
            if (caps.backLenses.isNotEmpty()) {
                Text(
                    "Lenses: " + caps.backLenses.joinToString { "${it.label} (${it.pixelArrayWidth}×${it.pixelArrayHeight})" },
                    color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp
                )
            }
            Text(
                "Unsupported features are hidden or fall back automatically — nothing here should crash the camera.",
                color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProSettingsSheet(vm: CameraViewModel, onDismiss: () -> Unit) {
    val caps = vm.capabilities
    val committed = vm.proSettings.collectAsState().value
    val exposureStops = vm.exposureStops.collectAsState().value
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var manual by remember { mutableStateOf(committed.manualEnabled) }
    var isoFraction by remember {
        mutableFloatStateOf(
            if (committed.iso != null && caps.isoMax > caps.isoMin) {
                (ln(committed.iso.toDouble() / caps.isoMin) / ln(caps.isoMax.toDouble() / caps.isoMin)).toFloat().coerceIn(0f, 1f)
            } else 0.35f
        )
    }
    var shutterNs by remember { mutableLongStateOf(committed.exposureTimeNs ?: 16_666_667L) }
    var whiteBalance by remember { mutableStateOf(committed.whiteBalancePreset) }
    var focusEnabled by remember { mutableStateOf(committed.focusDistanceDiopters != null) }
    var focusDiopters by remember { mutableFloatStateOf(committed.focusDistanceDiopters ?: 0f) }
    var ev by remember { mutableFloatStateOf(exposureStops) }

    val shutterOptions = remember(caps) {
        val all = listOf(
            "1/1000" to 1_000_000L, "1/500" to 2_000_000L, "1/250" to 4_000_000L,
            "1/125" to 8_000_000L, "1/60" to 16_666_667L, "1/30" to 33_333_333L,
            "1/15" to 66_666_667L, "1/8" to 125_000_000L, "1/4" to 250_000_000L,
            "1/2" to 500_000_000L, "1s" to 1_000_000_000L
        )
        if (caps.supportsManualExposureTime) {
            all.filter { it.second in caps.exposureTimeMinNs..caps.exposureTimeMaxNs }
                .ifEmpty { all }
        } else all
    }
    val isoValue = (caps.isoMin * (caps.isoMax.toDouble() / caps.isoMin).pow(isoFraction.toDouble())).toInt()
        .coerceIn(caps.isoMin, caps.isoMax)
    val wbPresets = listOf("Auto", "Daylight", "Cloudy", "Incandescent", "Fluorescent", "Shade")

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = Color(0xFF111318)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp).padding(bottom = 28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Pro controls", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Close Pro controls", tint = Color.White) }
            }
            ToggleRow(
                "Manual mode", "Locks AE/AF so ISO, shutter and focus stay where you put them",
                manual
            ) { manual = it }
            if (!manual) {
                Text("Enable manual mode, adjust, then tap Apply. The camera rebinds once with your values.", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
            }

            Text("ISO — $isoValue", color = Color.White, modifier = Modifier.padding(top = 10.dp))
            if (caps.supportsManualSensorSensitivity) {
                Slider(value = isoFraction, onValueChange = { isoFraction = it }, enabled = manual)
                Text("${caps.isoMin} – ${caps.isoMax}", color = Color.White.copy(alpha = 0.5f), fontSize = 11.sp)
            } else {
                Text("Manual ISO is not exposed by this device — AE handles sensitivity.", color = Color(0xFFFACC15), fontSize = 12.sp)
            }

            Text("Shutter speed", color = Color.White, modifier = Modifier.padding(top = 8.dp))
            if (caps.supportsManualExposureTime) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((label, ns) in shutterOptions) {
                        PillChip(label, shutterNs == ns) { if (manual) shutterNs = ns }
                    }
                }
            } else {
                Text("Manual shutter is not exposed by this device.", color = Color(0xFFFACC15), fontSize = 12.sp)
            }

            Text("Exposure compensation — ${if (ev > 0) "+" else ""}${"%.1f".format(ev)} EV", color = Color.White, modifier = Modifier.padding(top = 8.dp))
            Slider(value = ev, onValueChange = { ev = it }, valueRange = -2f..2f, steps = 7)

            Text("White balance", color = Color.White, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (preset in wbPresets) PillChip(preset, whiteBalance == preset) { whiteBalance = preset }
            }

            ToggleRow("Manual focus", "Slide from infinity (0) toward close focus", focusEnabled) { focusEnabled = it }
            if (caps.supportsManualFocus) {
                Slider(
                    value = focusDiopters,
                    onValueChange = { focusDiopters = it },
                    onValueChangeFinished = { },
                    valueRange = 0f..caps.minFocusDistanceDiopters.coerceAtLeast(0.1f),
                    enabled = manual && focusEnabled
                )
                Text(
                    if (focusDiopters < 0.05f) "Infinity" else "Close focus (%.1f diopters)".format(focusDiopters),
                    color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp
                )
            } else {
                Text("Manual focus is not exposed by this device — tap-to-focus is available.", color = Color(0xFFFACC15), fontSize = 12.sp)
            }

            Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    vm.setProSettings(
                        ProSettings(
                            manualEnabled = manual,
                            iso = if (manual && caps.supportsManualSensorSensitivity) isoValue else null,
                            exposureTimeNs = if (manual && caps.supportsManualExposureTime) shutterNs else null,
                            whiteBalancePreset = whiteBalance,
                            focusDistanceDiopters = if (manual && focusEnabled && caps.supportsManualFocus) focusDiopters else null
                        )
                    )
                    vm.setExposureStops(ev)
                    onDismiss()
                }) { Text("Apply") }
            }
        }
    }
}

@Composable
fun CompareDialog(vm: CameraViewModel) {
    val show by vm.showCompare.collectAsState()
    if (!show) return
    val ghost by vm.ghost.collectAsState()
    val lastUri by vm.lastCaptureUri.collectAsState()
    val reference = rememberBitmapFromUri(ghost.uri, 900)
    val captured = rememberBitmapFromUri(lastUri, 900)

    Dialog(onDismissRequest = vm::dismissCompare) {
        Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFF111318)) {
            Column(Modifier.padding(16.dp)) {
                Text("Ghost vs new shot", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Box(Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black)) {
                            reference?.let { Image(it.asImageBitmap(), "Reference photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        }
                        Text("Reference", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Box(Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black)) {
                            captured?.let { Image(it.asImageBitmap(), "New photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        }
                        Text("New photo", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = vm::dismissCompare) { Text("Close") }
                    Button(onClick = {
                        vm.dismissCompare()
                        lastUri?.let { vm.startEnhanceSession(it) }
                    }) { Text("Enhance new photo") }
                }
            }
        }
    }
}

@Composable
fun DocumentResultDialog(vm: CameraViewModel) {
    val session by vm.documentSession.collectAsState()
    val warped = session.warped ?: return
    val clipboard = LocalClipboardManager.current

    Dialog(onDismissRequest = vm::closeDocumentSession) {
        Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFF111318)) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                Text("Scanned document", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Image(
                    warped.asImageBitmap(), "Scanned document",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().height(240.dp).padding(vertical = 10.dp)
                        .clip(RoundedCornerShape(12.dp))
                )
                Text("Recognised text", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                Text(
                    text = session.ocrText.ifBlank { "No text recognised." },
                    color = Color.White, fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 170.dp).padding(vertical = 6.dp)
                )
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { clipboard.setText(AnnotatedString(session.ocrText)) }) { Text("Copy text") }
                    TextButton(onClick = vm::closeDocumentSession) { Text("Close") }
                    Button(onClick = vm::saveDocumentScan) { Text("Save scan") }
                }
            }
        }
    }
}

@Composable
fun PanoGuidance(vm: CameraViewModel, modifier: Modifier = Modifier) {
    val pano by vm.pano.collectAsState()
    val level by vm.level.collectAsState()
    if (!pano.isActive) return
    val totalRel = SphereStitcher.normaliseYaw(level.yawDegrees - pano.startYawDegrees)
    val sinceLast = SphereStitcher.normaliseYaw(level.yawDegrees - pano.lastCaptureYawDegrees)
    val instruction = when {
        pano.framesCount == 0 -> "Frame the start of the scene, then tap the shutter"
        abs(sinceLast) < 18f -> if (totalRel >= 0f) "Pan right slowly →" else "← Pan left slowly"
        abs(sinceLast) < 45f -> "Keep going — capture the next frame"
        else -> "Capture now, then keep panning"
    }
    Surface(
        shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.55f),
        modifier = modifier
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Panorama · ${pano.framesCount} frames", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(instruction, color = Color(0xFFFACC15), fontSize = 13.sp)
            Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in 0 until 10) {
                    Box(
                        Modifier.size(9.dp).clip(CircleShape)
                            .background(if (i < pano.framesCount) Color(0xFF4ADE80) else Color.White.copy(alpha = 0.3f))
                    )
                }
            }
            if (pano.isStitching) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Color(0xFF7DD3FC), strokeWidth = 2.dp)
                    Text(" Stitching…", color = Color.White, fontSize = 13.sp)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = vm::cancelPano) { Text("Cancel") }
                    Button(onClick = vm::finishPano, enabled = pano.framesCount >= 2) { Text("Finish") }
                }
            }
        }
    }
}

@Composable
fun SphereGuidance(vm: CameraViewModel, modifier: Modifier = Modifier) {
    val sphere by vm.sphere.collectAsState()
    val level by vm.level.collectAsState()
    if (!sphere.isActive) return
    val target = sphere.currentTarget
    val relYaw = SphereStitcher.normaliseYaw(level.yawDegrees - sphere.startYawDegrees)
    val relPitch = level.pitchDegrees - sphere.startPitchDegrees

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // Current-direction reticle (fixed centre)
        Box(
            Modifier.align(Alignment.Center).size(26.dp).clip(CircleShape)
                .border(2.dp, Color.White, CircleShape)
        )
        if (target != null) {
            val yawDelta = SphereStitcher.yawDeltaDegrees(relYaw, target.yawDegrees)
            val pitchDelta = target.pitchDegrees - relPitch
            val error = SphereStitcher.angularError(target, relYaw, relPitch)
            val aligned = error < 7f
            val dx = maxWidth * (yawDelta / 70f).coerceIn(-1f, 1f) * 0.5f
            val dy = maxHeight * (-pitchDelta / 60f).coerceIn(-1f, 1f) * 0.5f
            Box(
                Modifier.align(Alignment.Center).offset(x = dx, y = dy)
                    .size(58.dp).clip(CircleShape)
                    .border(3.dp, if (aligned) Color(0xFF4ADE80) else Color(0xFFFACC15), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (aligned) Color(0xFF4ADE80) else Color(0xFFFACC15)))
            }
            Canvas(Modifier.fillMaxSize()) {
                drawLine(Color.White.copy(alpha = 0.35f), Offset(size.width / 2, size.height / 2 - 40.dp.toPx()), Offset(size.width / 2, size.height / 2 + 40.dp.toPx()), 1.dp.toPx())
                drawLine(Color.White.copy(alpha = 0.35f), Offset(size.width / 2 - 40.dp.toPx(), size.height / 2), Offset(size.width / 2 + 40.dp.toPx(), size.height / 2), 1.dp.toPx())
            }
            Surface(
                shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.55f),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "360° · ${sphere.framesCount}/${SphereStitcher.targets().size} · ${target.label}",
                        color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp
                    )
                    Text(
                        if (aligned) "Aligned — tap the shutter" else "Move to the ring (${error.toInt()}° away)",
                        color = if (aligned) Color(0xFF4ADE80) else Color(0xFFFACC15), fontSize = 13.sp
                    )
                    if (sphere.isStitching) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Color(0xFF7DD3FC), strokeWidth = 2.dp)
                            Text(" Stitching sphere…", color = Color.White, fontSize = 13.sp)
                        }
                    } else {
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = vm::cancelSphere) { Text("Cancel") }
                            Button(onClick = vm::finishSphere, enabled = sphere.framesCount >= 4) { Text("Finish") }
                        }
                    }
                }
            }
        } else {
            Surface(
                shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.55f),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("All targets captured", color = Color.White, fontWeight = FontWeight.Bold)
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = vm::cancelSphere) { Text("Cancel") }
                        Button(onClick = vm::finishSphere) { Text("Stitch 360°") }
                    }
                }
            }
        }
    }
}

@Composable
fun SphereViewerDialog(uri: Uri?, onDismiss: () -> Unit) {
    if (uri == null) return
    val bitmap = rememberBitmapFromUri(uri, 2048)
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFF111318)) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("360° viewer", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    Text("Drag to look around", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Close 360 viewer", tint = Color.White) }
                }
                SphereViewer(
                    bitmap = bitmap,
                    modifier = Modifier.fillMaxWidth().height(380.dp).clip(RoundedCornerShape(14.dp)).background(Color.Black)
                )
            }
        }
    }
}
