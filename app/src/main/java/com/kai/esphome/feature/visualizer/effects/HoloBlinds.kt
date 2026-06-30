package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.sin

/**
 * HoloBlinds — horizontal animated sine-wave "blinds" oscillating with audio.
 * Reimagined from GLSL raymarched holographic blinds as 2D sine-wave ribbons.
 */
fun DrawScope.drawHoloBlinds(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    val blindCount = 35
    val blindH = h / blindCount.toFloat()
    val time = frame * 0.03f * spd
    val amp = (0.1f + bass * 0.4f * sens) * blindH

    for (i in 0 until blindCount) {
        val frac = i.toFloat() / blindCount
        val yBase = i * blindH + blindH / 2f

        // Sine displacement with mid-frequency modulation for twist
        val twist = sin(frac * Math.PI.toFloat() * 2f + time * 0.5f) * mid * 0.5f * sens
        val offset = sin(time * (0.5f + frac) + frac * Math.PI.toFloat() * 3f) * amp * (1f + twist)

        val y = yBase + offset

        // Color cycles through spectrum
        val hue = (180f + frac * 180f + hueShift + sin(time * 0.3f + frac) * 30f) % 360f
        val bright = (0.4f + bass * 0.4f + mid * 0.2f).coerceIn(0.2f, 1f)
        val alpha = (0.3f + frac * 0.5f).coerceIn(0.2f, 0.8f)

        val color = Color.hsv(hue, 0.9f, bright).copy(alpha = alpha)

        // Draw as a rounded horizontal ribbon
        val ribbonH = (blindH * 0.6f).coerceAtLeast(2f)
        val path = Path().apply {
            val leftX = 0f
            val rightX = w
            moveTo(leftX, y - ribbonH / 2f)
            lineTo(rightX, y - ribbonH / 2f + sin(time + frac * 5f) * 3f)
            lineTo(rightX, y + ribbonH / 2f + sin(time * 1.3f + frac * 7f) * 2f)
            lineTo(leftX, y + ribbonH / 2f)
            close()
        }
        drawPath(path, color)

        // Bright edge line on each blind
        val edgeColor = Color.hsv(hue, 0.7f, 1f).copy(alpha = alpha * 0.6f)
        drawLine(edgeColor, Offset(0f, y - ribbonH / 2f), Offset(w, y - ribbonH / 2f + sin(time + frac * 5f) * 3f), strokeWidth = 1.5f)
    }

    // Vertical scanner beam driven by treble
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)
    val beamX = w * (0.5f + sin(time * 0.2f) * 0.4f)
    val beamAlpha = (0.05f + treble * 0.2f * sens).coerceIn(0f, 0.3f)
    drawLine(Color.Cyan.copy(alpha = beamAlpha), Offset(beamX, 0f), Offset(beamX, h), strokeWidth = 3f * sc)
}
