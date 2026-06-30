package com.kai.esphome.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kai.esphome.feature.voice.VoiceAssistantEntity.UiState
import kotlin.math.min
import kotlin.math.sin

/**
 * Bifrost edge-glow overlay shown while the voice assistant is active.
 *
 * Instead of a full-screen takeover, a band of light (~10% of the screen)
 * hugs the screen edges and bleeds inward with transparency, leaving the
 * centre clear so the HA dashboard stays visible and tap-through. Light
 * "ribbons" flow around the border — the rainbow-bridge motif — with colour
 * and motion mirroring the assist_satellite state machine:
 * listening → processing → responding → idle.
 */
@Composable
fun VoiceAssistantOverlay(state: UiState, micLevel: Float) {
    AnimatedVisibility(
        visible = state != UiState.IDLE,
        enter = fadeIn(tween(250)),
        exit = fadeOut(tween(450)),
    ) {
        val transition = rememberInfiniteTransition(label = "bifrost")
        // Ribbons travelling around the perimeter (0..1 wraps once per cycle).
        val flow by transition.animateFloat(
            0f, 1f,
            infiniteRepeatable(tween(6000, easing = LinearEasing), RepeatMode.Restart),
            label = "flow",
        )
        // Slow breathing used for brightness shimmer / error flash.
        val pulse by transition.animateFloat(
            0f, 1f,
            infiniteRepeatable(tween(2000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "pulse",
        )
        val level by animateFloatAsState(
            targetValue = micLevel.coerceIn(0f, 1f),
            animationSpec = tween(120, easing = LinearEasing),
            label = "micLevel",
        )

        Box(modifier = Modifier.fillMaxSize()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawBifrostBorder(state, flow, pulse, level)
            }
            Text(
                text = when (state) {
                    UiState.LISTENING -> "Listening"
                    UiState.PROCESSING -> "Thinking"
                    UiState.RESPONDING -> "Responding"
                    UiState.ERROR -> "Something went wrong"
                    UiState.IDLE -> ""
                },
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 20.sp,
                fontWeight = FontWeight.Light,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 40.dp),
            )
        }
    }
}

private val ListenColor = Color(0xFF4FC3F7)  // cyan
private val ProcessColor = Color(0xFFB388FF) // violet
private val ErrorColor = Color(0xFFEF5350)   // red

/** Per-state look: base edge colour, how many flowing ribbons, and whether
 *  the ribbons cycle the full spectrum (Bifrost rainbow). */
private data class BorderStyle(
    val base: Color,
    val ribbons: Int,
    val rainbow: Boolean,
    val speed: Float,
    val baseAlpha: Float,
)

private fun styleFor(state: UiState): BorderStyle = when (state) {
    UiState.LISTENING -> BorderStyle(ListenColor, ribbons = 3, rainbow = false, speed = 0.6f, baseAlpha = 0.45f)
    UiState.PROCESSING -> BorderStyle(ProcessColor, ribbons = 4, rainbow = false, speed = 1.0f, baseAlpha = 0.45f)
    UiState.RESPONDING -> BorderStyle(ListenColor, ribbons = 6, rainbow = true, speed = 1.4f, baseAlpha = 0.40f)
    UiState.ERROR -> BorderStyle(ErrorColor, ribbons = 0, rainbow = false, speed = 0f, baseAlpha = 0.55f)
    UiState.IDLE -> BorderStyle(Color.Transparent, 0, false, 0f, 0f)
}

private fun DrawScope.drawBifrostBorder(state: UiState, flow: Float, pulse: Float, level: Float) {
    if (state == UiState.IDLE) return
    val s = styleFor(state)
    val w = size.width
    val h = size.height

    // Band width ≈ 10% of the short edge. In LISTENING it breathes with the
    // mic level so a louder voice pushes a thicker glow inward.
    val baseBand = min(w, h) * 0.11f
    val band = when (state) {
        UiState.LISTENING -> baseBand * (0.7f + 0.6f * level)
        UiState.ERROR -> baseBand * (0.85f + 0.25f * pulse)
        else -> baseBand * (0.9f + 0.12f * pulse)
    }

    val edgeAlpha = when (state) {
        UiState.LISTENING -> s.baseAlpha * (0.5f + 0.5f * level) + 0.12f
        UiState.ERROR -> s.baseAlpha * (0.55f + 0.45f * pulse)
        else -> s.baseAlpha * (0.8f + 0.2f * pulse)
    }

    // Four edge gradients, opaque at the very edge → transparent inward.
    // Additive blending so the corners overlap into a soft glow.
    val c = s.base.copy(alpha = edgeAlpha.coerceIn(0f, 1f))
    drawRect(
        brush = Brush.verticalGradient(listOf(c, Color.Transparent), startY = 0f, endY = band),
        topLeft = Offset(0f, 0f), size = androidx.compose.ui.geometry.Size(w, band),
        blendMode = BlendMode.Plus,
    )
    drawRect(
        brush = Brush.verticalGradient(listOf(Color.Transparent, c), startY = h - band, endY = h),
        topLeft = Offset(0f, h - band), size = androidx.compose.ui.geometry.Size(w, band),
        blendMode = BlendMode.Plus,
    )
    drawRect(
        brush = Brush.horizontalGradient(listOf(c, Color.Transparent), startX = 0f, endX = band),
        topLeft = Offset(0f, 0f), size = androidx.compose.ui.geometry.Size(band, h),
        blendMode = BlendMode.Plus,
    )
    drawRect(
        brush = Brush.horizontalGradient(listOf(Color.Transparent, c), startX = w - band, endX = w),
        topLeft = Offset(w - band, 0f), size = androidx.compose.ui.geometry.Size(band, h),
        blendMode = BlendMode.Plus,
    )

    // Flowing ribbons: soft light blobs travelling around the perimeter at the
    // mid-line of the band. In RESPONDING each ribbon takes a different hue so
    // the full spectrum streams around the screen — the rainbow bridge.
    val inset = band * 0.5f
    val blobR = band * 1.7f
    for (i in 0 until s.ribbons) {
        val t = (flow * s.speed + i.toFloat() / s.ribbons) % 1f
        val p = bandPoint(t, w, h, inset)
        val shimmer = 0.55f + 0.45f * sin((flow * s.speed + i * 0.5f) * 2f * Math.PI).toFloat()
        val hue = if (s.rainbow) (t * 360f) % 360f else hueOf(s.base)
        val ribbonColor = Color.hsv(hue, if (s.rainbow) 0.85f else 0.6f, 1f)
            .copy(alpha = (0.5f * shimmer).coerceIn(0f, 1f))
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(ribbonColor, Color.Transparent),
                center = p,
                radius = blobR,
            ),
            radius = blobR,
            center = p,
            blendMode = BlendMode.Plus,
        )
    }
}

/** Point on the rectangle perimeter (inset from the screen edge), parametrised
 *  t∈[0,1) clockwise from the top-left corner. */
private fun bandPoint(t: Float, w: Float, h: Float, inset: Float): Offset {
    val left = inset; val top = inset; val right = w - inset; val bottom = h - inset
    val ww = right - left; val hh = bottom - top
    val per = 2f * (ww + hh)
    var d = (((t % 1f) + 1f) % 1f) * per
    if (d < ww) return Offset(left + d, top)
    d -= ww
    if (d < hh) return Offset(right, top + d)
    d -= hh
    if (d < ww) return Offset(right - d, bottom)
    d -= hh
    return Offset(left, bottom - d)
}

/** Approximate hue (0..360) of a base colour for the non-rainbow ribbons. */
private fun hueOf(color: Color): Float {
    val r = color.red; val g = color.green; val b = color.blue
    val max = maxOf(r, g, b); val mindelta = max - minOf(r, g, b)
    if (mindelta < 1e-4f) return 0f
    val h = when (max) {
        r -> 60f * (((g - b) / mindelta) % 6f)
        g -> 60f * (((b - r) / mindelta) + 2f)
        else -> 60f * (((r - g) / mindelta) + 4f)
    }
    return (h + 360f) % 360f
}
