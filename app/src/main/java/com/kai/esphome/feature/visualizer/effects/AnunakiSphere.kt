package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * AnunakiSphere — animated 2D fractal pattern with concentric circles.
 * Modular arithmetic + sine creates repeating radial patterns.
 * Bass drives zoom/scale oscillation; mids drive pattern evolution.
 */
fun DrawScope.drawAnunakiSphere(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    val maxR = minOf(w, h) * 0.48f * sc
    val time = frame * 0.025f * spd
    val zoom = 1f + bass * 0.5f * sens * sin(time * 0.5f)
    val rings = 10
    val subRings = 8

    for (r in 0 until rings) {
        val frac = (r + 1).toFloat() / rings
        val baseR = maxR * frac * zoom
        val hueOff = sin(frac * Math.PI.toFloat() * 2f + time * 0.5f + mid * 2f) * 30f

        for (s in 0 until subRings) {
            val sFrac = s.toFloat() / subRings
            val rOff = sFrac * (maxR / rings.toFloat()) * 0.3f
            val radius = (baseR + rOff).coerceAtMost(maxR)

            val pattern = sin(radius * 0.1f * zoom + time)
            val pattern2 = sin(radius * 0.05f * zoom - time * 0.7f + mid * 3f)
            val pattern3 = (radius * 0.03f * zoom % 1f) * 2f - 1f

            val alpha = (0.05f + (pattern * 0.5f + 0.5f) * 0.4f * (1f - frac)).coerceIn(0.02f, 0.5f)
            val hue = (frac * 360f + hueOff + hueShift + pattern2 * 30f + sFrac * 20f) % 360f
            val bright = (0.3f + (pattern3 * 0.5f + 0.5f) * 0.5f).coerceIn(0.2f, 1f)

            val startAngle = sFrac * 2f * Math.PI.toFloat()
            val sweepAngle = 2f * Math.PI.toFloat() / subRings * 0.85f

            val path = Path()
            val pts = 8
            for (i in 0..pts) {
                val a = startAngle + (i.toFloat() / pts) * sweepAngle
                val px = cx + cos(a) * radius
                val py = cy + sin(a) * radius
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, Color.hsv(hue, 0.9f, bright).copy(alpha = alpha))
        }
    }

    val coreR = maxR * 0.1f
    drawCircle(Color.hsv(hueShift, 0.5f, 0.5f).copy(alpha = 0.15f), radius = coreR * 3f, center = Offset(cx, cy))
    drawCircle(Color.hsv(hueShift, 0.5f, 0.8f).copy(alpha = 0.3f), radius = coreR * 1.5f, center = Offset(cx, cy))
}
