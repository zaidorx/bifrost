package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * Shambhala — concentric rotating polygon rings with psychedelic colors.
 * 10–15 concentric polygon rings (6–12 sides) with audio-reactive rotation + size.
 */
fun DrawScope.drawShambhala(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    val rings = 12
    val maxR = minOf(w, h) * 0.45f * sc
    val time = frame * 0.02f * spd

    for (r in 0 until rings) {
        val frac = (r + 1).toFloat() / rings
        val sides = (6 + (r % 5)).coerceAtLeast(3)
        val baseR = maxR * frac
        val pulseR = baseR * (1f + bass * 0.2f * sens * sin(frac * Math.PI.toFloat() * 2f + time))
        val rotSpeed = 0.1f + frac * 0.3f + mid * 0.2f * sens
        val rotation = time * rotSpeed + r * 0.5f

        val hue = (r * 30f + hueShift + sin(time + frac) * 40f) % 360f
        val alpha = (0.15f + frac * 0.5f).coerceIn(0.05f, 0.7f)
        val bright = (0.3f + bass * 0.4f).coerceIn(0.2f, 1f)

        // Generate polygon vertices
        val path = Path()
        for (i in 0..sides) {
            val angle = rotation + (i.toFloat() / sides) * 2f * Math.PI.toFloat()
            val vx = cx + cos(angle) * pulseR
            val vy = cy + sin(angle) * pulseR
            if (i == 0) path.moveTo(vx, vy) else path.lineTo(vx, vy)
        }
        path.close()

        val color = Color.hsv(hue, 0.9f, bright).copy(alpha = alpha)
        drawPath(path, color)
        drawPath(path, Color.hsv(hue, 0.7f, 1f).copy(alpha = alpha * 0.5f), style = Stroke(width = 1.5f * sc))
    }
}
