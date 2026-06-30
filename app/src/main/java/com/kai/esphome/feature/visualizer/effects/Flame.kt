package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings

/**
 * Particle-based fire simulation — 200+ flame particles rising from the bottom.
 * Bass drives flame height and new particle spawn rate.
 * Reimagined from the GLSL raymarched flame shader as a 2D particle system.
 */
fun DrawScope.drawFlame(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)
    val energy = bands.average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF08060A), Offset.Zero, Size(w, h))

    // Spawn new flame particles based on bass
    val spawnRate = (3 + (bass * 8 * sens).toInt()).coerceAtLeast(1)
    val flameHeight = (0.3f + bass * 0.7f * sens).coerceIn(0.1f, 1f) * h * 0.7f

    repeat(spawnRate.coerceAtMost(12)) {
        if (flameParts.size < 400) {
            val baseX = w / 2f + (Math.random().toFloat() - 0.5f) * w * 0.3f
            flameParts.add(FlamePart(
                x = baseX,
                y = h - 10f,
                vx = (Math.random().toFloat() - 0.5f) * 0.8f * spd,
                vy = -(1f + Math.random().toFloat() * 2f) * spd * (0.5f + bass * 0.5f),
                life = 0,
                maxLife = 60 + (Math.random().toFloat() * 80).toInt(),
                size = (3f + Math.random().toFloat() * 6f) * sc,
            ))
        }
    }

    // Update and draw particles
    val iter = flameParts.listIterator()
    while (iter.hasNext()) {
        val p = iter.next()
        p.life++
        p.x += p.vx + (Math.random().toFloat() - 0.5f) * 0.5f * spd
        p.y += p.vy
        p.vy *= 0.98f // deceleration

        val lifeFrac = (p.life.toFloat() / p.maxLife).coerceIn(0f, 1f)

        if (lifeFrac >= 1f || p.y < -20f) {
            iter.remove()
            continue
        }

        // Color gradient: yellow → orange → red → dark red over lifetime
        val hue = when {
            lifeFrac < 0.2f -> 50f  // yellow
            lifeFrac < 0.5f -> 30f  // orange
            lifeFrac < 0.8f -> 10f  // red
            else -> 0f              // dark red
        }
        val sat = (1f - lifeFrac * 0.5f).coerceIn(0.3f, 1f)
        val bright = (1f - lifeFrac * 0.7f).coerceIn(0.2f, 1f)
        val alpha = (1f - lifeFrac * lifeFrac).coerceIn(0.1f, 1f)

        val color = Color.hsv(
            (hue + hueShift * 0.2f) % 360f,
            sat,
            bright,
        ).copy(alpha = alpha * (0.5f + treble * 0.5f * sens).coerceIn(0f, 1f))

        // Multi-pass glow: outer glow + core
        val r = p.size * (1f + lifeFrac * 0.3f)
        drawCircle(color.copy(alpha = alpha * 0.2f), radius = r * 1.5f, center = Offset(p.x, p.y))
        drawCircle(color.copy(alpha = alpha * 0.4f), radius = r * 1.0f, center = Offset(p.x, p.y))
        drawCircle(Color.hsv(50f, 0.3f, 1f).copy(alpha = alpha * 0.3f), radius = r * 0.5f, center = Offset(p.x, p.y))
    }

    // Ground glow (heat haze at bottom)
    for (i in 0 until 5) {
        val gw = w * (0.2f + i * 0.15f)
        val gh = 10f + bass * 20f * sens * (1f - i * 0.15f)
        val gx = w / 2f - gw / 2f
        val gy = h - gh
        val alpha = (0.05f + energy * 0.15f) * (1f - i * 0.15f)
        drawRect(Color.hsv(30f, 0.8f, 0.5f).copy(alpha = alpha), Offset(gx, gy), Size(gw, gh))
    }
}

private data class FlamePart(
    var x: Float, var y: Float,
    var vx: Float, var vy: Float,
    var life: Int, val maxLife: Int,
    val size: Float,
)

private val flameParts = mutableListOf<FlamePart>()
