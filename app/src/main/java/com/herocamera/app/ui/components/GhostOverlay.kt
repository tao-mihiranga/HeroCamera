package com.herocamera.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.herocamera.app.domain.OverlayBlend
import com.herocamera.app.ui.GhostState

/**
 * The "Gallery Ghost" — a previously captured photo floated over the live viewfinder so the
 * user can re-shoot the same framing (match-the-shot). It is display-only: capture paths in
 * the ViewModel never read this bitmap, so the saved photo never contains the ghost.
 *
 * Gestures: one-finger drag pans, pinch zooms, two-finger twist rotates — all independently
 * of the camera zoom. When locked, touches pass through to focus/zoom handling.
 */
@Composable
fun GhostOverlay(
    ghost: GhostState,
    opacity: Float,
    onTransform: (panX: Float, panY: Float, zoomFactor: Float, rotationDelta: Float) -> Unit,
    onSplitChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val bitmap = when (ghost.blend) {
        OverlayBlend.EDGE -> ghost.edgeBitmap ?: ghost.bitmap
        else -> ghost.bitmap
    } ?: return

    BoxWithConstraints(modifier = modifier.fillMaxSize().clipToBounds()) {
        val fullWidth = maxWidth
        val image = bitmap.asImageBitmap()
        val layerModifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                translationX = ghost.offsetX
                translationY = ghost.offsetY
                scaleX = ghost.scale
                scaleY = ghost.scale
                rotationZ = ghost.rotationDegrees
                alpha = if (ghost.visible) opacity.coerceIn(0f, 1f) else 0f
            }

        val gestureModifier = if (!ghost.locked) {
            Modifier.pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, rotation ->
                    onTransform(pan.x, pan.y, zoom, rotation)
                }
            }
        } else Modifier

        when (ghost.blend) {
            OverlayBlend.SPLIT -> {
                // Left slice of the frame shows the ghost; dragging the divider moves the split.
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .fillMaxHeight()
                        .width(fullWidth * ghost.splitFraction)
                        .clipToBounds()
                ) {
                    Box(Modifier.width(fullWidth).fillMaxHeight().then(gestureModifier)) {
                        Image(
                            bitmap = image,
                            contentDescription = "Ghost reference",
                            contentScale = ContentScale.Crop,
                            modifier = layerModifier
                        )
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = fullWidth * ghost.splitFraction - 14.dp)
                        .width(28.dp)
                        .fillMaxHeight()
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures { change, dragAmount ->
                                val dxFraction = dragAmount / size.width.toFloat().coerceAtLeast(1f)
                                onSplitChange((ghost.splitFraction + dxFraction).coerceIn(0f, 1f))
                                change.consume()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.9f))
                    )
                }
            }
            else -> {
                Box(Modifier.fillMaxSize().then(gestureModifier)) {
                    Image(
                        bitmap = image,
                        contentDescription = "Ghost reference",
                        contentScale = ContentScale.Crop,
                        modifier = layerModifier
                    )
                }
            }
        }

        if (ghost.blend == OverlayBlend.SPLIT) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .width(240.dp)
                    .padding(bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Split", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Slider(
                    value = ghost.splitFraction,
                    onValueChange = onSplitChange,
                    valueRange = 0f..1f
                )
            }
        }
    }
}
