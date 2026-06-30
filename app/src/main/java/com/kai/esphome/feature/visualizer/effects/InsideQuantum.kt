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
 * InsideQuantum — rotating geometric tunnel of polygon rings with sine-wave warp.
 * 12-16 rings, each with 3-8 sides, displaced by audio-reactive sine warp.
 */
fun DrawScope.drawInsideQuantum(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    val rings = 14
    val maxR = minOf(w, h) * 0.45f * sc
    val time = frame * 0.02f * spd
    val depthSpeed = 0.3f + bass * 0.5f * sens
    val warpAmp = 0.1f + mid * 0.2f * sens

    for (r in 0 until rings) {
        val frac = (r + 1).toFloat() / rings
        val baseR = maxR * frac

        // Tunnel depth animation
        val depthOff = sin(time * depthSpeed + frac * Math.PI.toFloat() * 2f) * maxR * 0.15f * frac
        val radius = (baseR + depthOff).coerceAtLeast(5f)

        val sides = (4 + (r % 5)).coerceIn(3, 8)
        val rotSpeed = 0.1f + frac * 0.4f
        val rotation = time * rotSpeed + r * 0.3f

        val hue = (r * 25f + hueShift + sin(time * 0.3f + frac) * 40f) % 360f
        val alpha = (0.1f + (1f - frac) * 0.5f).coerceIn(0.05f, 0.6f)
        val bright = (0.3f + bass * 0.4f).coerceIn(0.2f, 1f)

        val path = Path()
        for (i in 0..sides) {
            val angle = rotation + (i.toFloat() / sides) * 2f * Math.PI.toFloat()
            // Sine wave displacement on each vertex
            val warp = sin(angle * 2f + time * 2f + frac * 3f) * warpAmp * radius
            val r2 = radius + warp
            val px = cx + cos(angle) * r2
            val py = cy + sin(angle) * r2
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()

        val color = Color.hsv(hue, 0.9f, bright).copy(alpha = alpha)
        drawPath(path, color.copy(alpha = alpha * 0.3f)) // fill
        drawPath(path, color.copy(alpha = alpha * 0.8f), style = Stroke(width = 1.5f * sc)) // wireframe
    }

    // Center glow
    drawCircle(Color.hsv(hueShift, 0.5f, 0.8f).copy(alpha = 0.15f), radius = maxR * 0.08f, center = Offset(cx, cy))
}
