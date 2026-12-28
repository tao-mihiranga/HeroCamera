package com.herocamera.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.herocamera.app.ui.EnhanceSession

private enum class CompareMode { ORIGINAL, ENHANCED, SPLIT }

/**
 * AI Enhance editor: original/enhanced/split preview (drag the divider for a before/after
 * wipe), enhancement strength and portrait-blur sliders. Previews are generated at 1600 px;
 * "Save enhanced" re-runs the pipeline on the full capture in the background.
 */
@Composable
fun EnhanceEditor(
    session: EnhanceSession,
    onClose: () -> Unit,
    onPreviewChange: (strength: Float, portraitBlur: Float) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier
) {
    val original = session.originalPreview ?: return
    var mode by remember { mutableStateOf(CompareMode.SPLIT) }
    var strength by remember(session.sourceUri) { mutableFloatStateOf(session.strength) }
    var portraitBlur by remember(session.sourceUri) { mutableFloatStateOf(session.portraitBlur) }
    var splitFraction by remember { mutableFloatStateOf(0.5f) }

    LaunchedEffect(strength, portraitBlur) {
        kotlinx.coroutines.delay(260)
        onPreviewChange(strength, portraitBlur)
    }

    Column(modifier = modifier.fillMaxSize().background(Color.Black)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = "Close editor", tint = Color.White)
            }
            Text("AI Enhance", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (session.isProcessing) {
                CircularProgressIndicator(Modifier.size(20.dp), color = Color(0xFF7DD3FC), strokeWidth = 2.dp)
            }
            TextButton(
                onClick = onSave,
                enabled = session.hasEnhancedPreview && !session.isProcessing
            ) { Text("Save enhanced", color = Color(0xFF7DD3FC)) }
        }

        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            val fullW = maxWidth
            val enhancedBitmap = session.enhancedPreview
            val showingBitmap = when (mode) {
                CompareMode.ENHANCED -> enhancedBitmap ?: original
                else -> original
            }
            Image(
                bitmap = showingBitmap.asImageBitmap(),
                contentDescription = "Photo preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
            if (mode == CompareMode.SPLIT && enhancedBitmap != null) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .fillMaxHeight()
                        .width(fullW * splitFraction)
                        .clipToBounds()
                ) {
                    Box(Modifier.width(fullW).fillMaxHeight()) {
                        Image(
                            bitmap = enhancedBitmap.asImageBitmap(),
                            contentDescription = "Enhanced photo",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                val dividerModifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = fullW * splitFraction - 15.dp)
                    .width(30.dp)
                    .fillMaxHeight()
                    .pointerInput(maxWidth) {
                        detectHorizontalDragGestures { change, dragAmount ->
                            splitFraction = (splitFraction + dragAmount / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                            change.consume()
                        }
                    }
                Box(dividerModifier, contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(50))
                            .background(Color.White)
                    )
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                            .border(1.dp, Color.Black.copy(alpha = 0.2f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("↔", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
                Text(
                    "Enhanced", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 8.dp, vertical = 4.dp)
                )
                Text(
                    "Original", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            PillChip("Original", mode == CompareMode.ORIGINAL) { mode = CompareMode.ORIGINAL }
            PillChip("Enhanced", mode == CompareMode.ENHANCED) { mode = CompareMode.ENHANCED }
            PillChip("Split", mode == CompareMode.SPLIT) { mode = CompareMode.SPLIT }
        }

        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Enhancement", color = Color.White, fontSize = 13.sp)
                Text("${(strength * 100).toInt()}%", color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
            }
            Slider(value = strength, onValueChange = { strength = it }, valueRange = 0.05f..1f)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Portrait background blur", color = Color.White, fontSize = 13.sp)
                Text("${(portraitBlur * 100).toInt()}%", color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
            }
            Slider(value = portraitBlur, onValueChange = { portraitBlur = it }, valueRange = 0f..1f)
            Text(
                "Portrait blur needs a detected face; without one the centre of the frame is kept sharp.",
                color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp,
                modifier = Modifier.padding(bottom = 14.dp)
            )
        }
    }
}
