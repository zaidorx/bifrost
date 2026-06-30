package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * AurumLeaf — golden ratio spiral arms extending from center, pulsing with audio.
 * 8 rotating phi-spiral arms, each a chain of connected circles in gold/amber hues.
 * Bass drives arm length; multi-pass alpha for glow.
 */
fun DrawScope.drawAurumLeaf(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF08060A), Offset.Zero, Size(w, h))

    val arms = 8
    val time = frame * 0.025f * spd
    val baseLen = minOf(w, h) * 0.35f * sc
    val armLen = baseLen * (0.6f + bass * 0.4f * sens)

    val phi = (1f + kotlin.math.sqrt(5f)) / 2f // golden ratio

    for (a in 0 until arms) {
        val armAngle = (a.toFloat() / arms) * 2f * Math.PI.toFloat() + time * 0.3f
        val hue = (45f + a * 10f + hueShift + mid * 20f) % 360f
        val alpha = (0.4f + mid * 0.4f).coerceIn(0.2f, 0.9f)
        val bright = (0.5f + bass * 0.4f).coerceIn(0.2f, 1f)
        val color = Color.hsv(hue, 0.85f, bright).copy(alpha = alpha)

        // Phi-spiral points along this arm
        val points = 15
        for (p in 0 until points) {
            val frac = (p + 1).toFloat() / points
            val spiralAngle = armAngle + frac * phi * Math.PI.toFloat() * 2f
            val r = frac * armLen
            val px = cx + cos(spiralAngle) * r
            val py = cy + sin(spiralAngle) * r

            val size = (4f + (1f - frac) * 8f) * sc * (0.8f + bass * 0.2f)

            // Multi-pass glow
            drawCircle(color.copy(alpha = alpha * 0.15f), radius = size * 1.5f, center = Offset(px, py))
            drawCircle(color.copy(alpha = alpha * 0.3f), radius = size, center = Offset(px, py))
            drawCircle(Color.hsv(hue, 0.3f, 1f).copy(alpha = alpha * 0.5f), radius = size * 0.5f, center = Offset(px, py))
        }

        // Connecting line along the arm
        for (p in 0 until points - 1) {
            val frac1 = (p + 1).toFloat() / points
            val frac2 = (p + 2).toFloat() / points
            val ang1 = armAngle + frac1 * phi * Math.PI.toFloat() * 2f
            val ang2 = armAngle + frac2 * phi * Math.PI.toFloat() * 2f
            val r1 = frac1 * armLen
            val r2 = frac2 * armLen
            drawLine(
                color.copy(alpha = alpha * 0.2f),
                Offset(cx + cos(ang1) * r1, cy + sin(ang1) * r1),
                Offset(cx + cos(ang2) * r2, cy + sin(ang2) * r2),
                strokeWidth = (1f + (1f - frac1) * 3f) * sc,
            )
        }
    }

    // Central glow
    val coreR = 8f * sc
    drawCircle(Color.hsv(50f, 0.8f, 0.8f).copy(alpha = 0.3f), radius = coreR * 3f, center = Offset(cx, cy))
    drawCircle(Color.hsv(50f, 0.6f, 1f).copy(alpha = 0.5f), radius = coreR * 1.5f, center = Offset(cx, cy))
    drawCircle(Color.White.copy(alpha = 0.4f), radius = coreR, center = Offset(cx, cy))
}
