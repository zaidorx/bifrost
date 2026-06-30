package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * Aurora Waves — 4–6 layered sine-wave "curtains" in cyan/green/purple hues.
 * Reimagined from the GLSL raymarched aurora shader as 2D sine-wave arcs.
 * Bass drives wave amplitude; treble drives glow intensity.
 */
fun DrawScope.drawAuroraWaves(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)
    val energy = bands.average().toFloat().coerceIn(0f, 1f)

    val time = frame * 0.02f * spd

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    // 6 layered aurora curtains, each a sine-wave path horizontally
    val layers = 6
    val layerHues = listOf(180f, 200f, 250f, 300f, 330f, 170f) // cyan→blue→purple→magenta→cyan

    for (l in 0 until layers) {
        val layerFrac = l.toFloat() / layers
        val hue = (layerHues[l] + hueShift + layerFrac * 20f) % 360f
        val amp = (0.08f + layerFrac * 0.12f) * (1f + bass * 0.8f * sens)
        val freq = 1.5f + layerFrac * 3.5f
        val phase = layerFrac * Math.PI.toFloat() * 2f
        val yBase = cy * (0.2f + layerFrac * 1.2f)
        val glowAlpha = (0.06f + treble * 0.25f * sens + energy * 0.08f).coerceIn(0.02f, 0.5f)
        val color = Color.hsv(hue, 0.8f, 0.5f + treble * 0.3f)

        // Primary wave path
        val path = Path()
        val steps = (w / 4f).toInt().coerceAtLeast(40)
        for (i in 0..steps) {
            val x = (i.toFloat() / steps) * w
            val t = time * (0.8f + layerFrac * 0.4f)
            val wave1 = sin(x * 0.002f * freq + t + phase) * amp * h
            val wave2 = sin(x * 0.005f * freq * 0.7f + t * 1.3f + phase * 2f) * amp * h * 0.5f
            val wave3 = sin(x * 0.001f * freq * 2.5f - t * 0.8f) * amp * h * 0.3f
            val y = yBase + wave1 + wave2 + wave3 + mid * sin(x * 0.003f + time * 1.5f) * 20f * sens
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        // Multi-pass alpha glow — draw same path at decreasing widths (simulating glow)
        val widths = listOf(48f, 32f, 20f, 10f, 4f, 2f)
        val alphas = listOf(0.03f, 0.05f, 0.08f, 0.15f, 0.3f, 0.5f)
        for (p in widths.indices) {
            val alpha = alphas[p] * glowAlpha * (1f - layerFrac * 0.3f)
            drawPath(path, color.copy(alpha = alpha), style = Stroke(width = widths[p] * sc, cap = StrokeCap.Round))
        }
    }

    // Subtle horizontal highlights at wave peaks
    val peakAlpha = (0.03f + treble * 0.1f * sens).coerceIn(0f, 0.2f)
    for (i in 0 until 3) {
        val y = cy * (0.3f + i * 0.3f) + sin(time * 0.5f + i * 2f) * 20f
        val highlight = Color.hsv((190f + i * 40f + hueShift) % 360f, 0.9f, 0.8f)
        drawLine(highlight.copy(alpha = peakAlpha), Offset(0f, y), Offset(w, y), strokeWidth = 2f * sc)
    }

    // Tiny star-like dots from treble
    if (treble > 0.1f) {
        val starCount = (treble * 20).toInt().coerceAtLeast(1)
        repeat(starCount) {
            val sx = Math.random().toFloat() * w
            val sy = Math.random().toFloat() * h * 0.5f
            val alpha = Math.random().toFloat() * treble * 0.3f
            drawCircle(Color.White.copy(alpha = alpha), radius = (0.5f + Math.random().toFloat()) * sc, center = Offset(sx, sy))
        }
    }
}
