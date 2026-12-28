package com.herocamera.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.herocamera.app.domain.CameraMode
import com.herocamera.app.domain.GridType
import com.herocamera.app.domain.LevelInfo
import com.herocamera.app.domain.LensInfo
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

@Composable
fun RoundIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    selected: Boolean = false,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(if (selected) Color.White else Color.Black.copy(alpha = 0.42f))
            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
fun ToolbarIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    RoundIconButton(contentDescription = description, onClick = onClick, selected = selected) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (selected) Color.Black else Color.White,
            modifier = Modifier.size(21.dp)
        )
    }
}

@Composable
fun PillChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Color.White else Color.Black.copy(alpha = 0.45f))
            .border(1.dp, if (selected) Color.White else Color.White.copy(alpha = 0.4f), RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(
            text = text,
            color = if (selected) Color.Black else Color.White,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
        )
    }
}

@Composable
fun ModeSelector(
    modes: List<CameraMode>,
    selected: CameraMode,
    onSelect: (CameraMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(selected) {
        val idx = modes.indexOf(selected)
        // Rough centring: scroll so the selected pill is near the middle.
        val approxItemWidthPx = 260 // px heuristic; exactness is not critical for a pill strip
        val target = (idx * approxItemWidthPx - 300).coerceAtLeast(0)
        scrollState.animateScrollTo(target)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (mode in modes) {
            val isSelected = mode == selected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clickable { onSelect(mode) }
            ) {
                Text(
                    text = mode.label,
                    color = if (isSelected) Color(0xFFFACC15) else Color.White.copy(alpha = 0.75f),
                    fontSize = 15.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                )
                Box(
                    Modifier
                        .padding(top = 3.dp)
                        .size(width = if (isSelected) 22.dp else 0.dp, height = 2.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFFFACC15))
                )
            }
        }
    }
}

@Composable
fun ZoomPills(
    lenses: List<LensInfo>,
    selectedLensId: String?,
    currentZoom: Float,
    onLensClick: (LensInfo) -> Unit,
    modifier: Modifier = Modifier
) {
    if (lenses.isEmpty()) return
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (lens in lenses) {
            val selected = lens.cameraId == selectedLensId ||
                (selectedLensId == null && kotlin.math.abs(currentZoom - lens.zoomRelativeToMain) < 0.08f)
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (selected) Color.White.copy(alpha = 0.92f) else Color.Black.copy(alpha = 0.5f))
                    .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                    .clickable { onLensClick(lens) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = lens.label,
                    color = if (selected) Color.Black else Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

/** Big shutter: tap = capture/record toggle, press-and-hold (350 ms+) = burst in photo modes. */
@Composable
fun ShutterButton(
    isVideoMode: Boolean,
    isRecording: Boolean,
    enabled: Boolean,
    onSingleClick: () -> Unit,
    onBurstStart: () -> Unit,
    onBurstEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(78.dp)
            .clip(CircleShape)
            .border(4.dp, Color.White, CircleShape)
            .background(Color.Black.copy(alpha = 0.25f))
            .pointerInput(isVideoMode, enabled) {
                if (enabled) detectTapGestures(onPress = {
                    if (isVideoMode) {
                        tryAwaitRelease()
                        onSingleClick()
                    } else {
                        val releasedQuickly = withTimeoutOrNull(350) { tryAwaitRelease() } != null
                        if (releasedQuickly) {
                            onSingleClick()
                        } else {
                            onBurstStart()
                            tryAwaitRelease()
                            onBurstEnd()
                        }
                    }
                })
            },
        contentAlignment = Alignment.Center
    ) {
        if (isRecording) {
            Box(
                Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFFEF4444))
            )
        } else {
            Box(
                Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .background(if (isVideoMode) Color(0xFFEF4444) else Color.White)
            )
        }
    }
}

@Composable
fun GridOverlay(gridType: GridType, aligned: Boolean, modifier: Modifier = Modifier) {
    if (gridType == GridType.OFF) return
    Canvas(modifier = modifier) {
        val lineColor = if (aligned) Color(0xFF4ADE80).copy(alpha = 0.85f) else Color.White.copy(alpha = 0.32f)
        val stroke = 1.2.dp.toPx()
        when (gridType) {
            GridType.THIRDS -> {
                for (i in 1..2) {
                    val x = size.width * i / 3f
                    drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), stroke)
                    val y = size.height * i / 3f
                    drawLine(lineColor, Offset(0f, y), Offset(size.width, y), stroke)
                }
            }
            GridType.FOURTHS -> {
                for (i in 1..3) {
                    val x = size.width * i / 4f
                    drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), stroke)
                    val y = size.height * i / 4f
                    drawLine(lineColor, Offset(0f, y), Offset(size.width, y), stroke)
                }
            }
            GridType.GOLDEN -> {
                val phi = 0.618f
                val gx = size.width * phi
                val gy = size.height * phi
                drawLine(lineColor, Offset(gx, 0f), Offset(gx, size.height), stroke)
                drawLine(lineColor, Offset(size.width - gx, 0f), Offset(size.width - gx, size.height), stroke)
                drawLine(lineColor, Offset(0f, gy), Offset(size.width, gy), stroke)
                drawLine(lineColor, Offset(0f, size.height - gy), Offset(size.width, size.height - gy), stroke)
                drawCircle(lineColor, radius = size.minDimension * 0.16f, center = center, style = Stroke(stroke))
            }
            GridType.CROSS -> {
                drawLine(lineColor, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), stroke)
                drawLine(lineColor, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), stroke)
            }
            GridType.OFF -> Unit
        }
    }
}

/** Gyro horizon bubble: turns green inside ±1.6° roll. Small enough to collect its own flow. */
@Composable
fun LevelIndicator(level: LevelInfo, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(width = 130.dp, height = 30.dp)) {
        val cy = size.height / 2
        val alignedColor = Color(0xFF4ADE80)
        val lineColor = if (level.isAligned) alignedColor else Color.White.copy(alpha = 0.8f)
        drawLine(lineColor, Offset(6f, cy), Offset(size.width - 6f, cy), 1.5.dp.toPx())
        drawLine(lineColor, Offset(size.width / 2, 4f), Offset(size.width / 2, size.height - 4f), 1.5.dp.toPx())
        val bubbleFraction = (level.rollDegrees / 12f).coerceIn(-1f, 1f)
        val pitchFraction = (level.pitchDegrees / 25f).coerceIn(-1f, 1f)
        val bx = size.width / 2 + bubbleFraction * (size.width / 2 - 14.dp.toPx())
        val by = cy + pitchFraction * (size.height / 2 - 8.dp.toPx())
        drawCircle(
            color = if (level.isAligned) alignedColor else Color(0xFFFACC15),
            radius = 7.dp.toPx(),
            center = Offset(bx, by)
        )
        drawCircle(
            color = if (level.isAligned) alignedColor else Color.White,
            radius = 12.dp.toPx(),
            center = Offset(size.width / 2, cy),
            style = Stroke(1.5.dp.toPx())
        )
    }
}

/**
 * Focus ring + floating vertical exposure slider (drag vertically to change EV).
 * Positioned by the parent at the tap point.
 */
@Composable
fun FocusIndicator(
    locked: Boolean,
    exposureStops: Float,
    onExposureChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.size(width = 150.dp, height = 130.dp)) {
        // Ring
        Canvas(
            Modifier
                .align(Alignment.CenterStart)
                .size(72.dp)
        ) {
            val c = if (locked) Color(0xFFFACC15) else Color.White
            val corner = size.minDimension * 0.28f
            val stroke = 2.dp.toPx()
            // Corner brackets
            val positions = listOf(
                Offset(0f, corner) to Offset(0f, 0f), Offset(0f, 0f) to Offset(corner, 0f),
                Offset(size.width - corner, 0f) to Offset(size.width, 0f), Offset(size.width, 0f) to Offset(size.width, corner),
                Offset(size.width, size.height - corner) to Offset(size.width, size.height), Offset(size.width, size.height) to Offset(size.width - corner, size.height),
                Offset(corner, size.height) to Offset(0f, size.height), Offset(0f, size.height) to Offset(0f, size.height - corner)
            )
            for ((a, b) in positions) drawLine(c, a, b, stroke)
        }
        if (locked) {
            Icon(
                Icons.Filled.Lock,
                contentDescription = "AE/AF locked",
                tint = Color(0xFFFACC15),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 24.dp)
                    .size(20.dp)
            )
        }
        // Exposure track
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(36.dp)
        ) {
            Text("+", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Box(
                Modifier
                    .width(30.dp)
                    .height(104.dp)
                    .pointerInput(exposureStops) {
                        detectVerticalDragGestures { change, dragAmount ->
                            onExposureChange((exposureStops - dragAmount * 0.008f).coerceIn(-2f, 2f))
                            change.consume()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .width(4.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.45f))
                )
                val fraction = ((exposureStops + 2f) / 4f).coerceIn(0f, 1f)
                Box(
                    Modifier
                        .offset { IntOffset(0, ((0.5f - fraction) * 88).dp.roundToPx()) }
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
            }
            Text("−", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(
                text = "${if (exposureStops > 0) "+" else ""}${"%.1f".format(exposureStops)}",
                color = Color.White,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)
    )
}
