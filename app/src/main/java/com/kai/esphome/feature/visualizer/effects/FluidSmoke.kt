package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Fluid smoke particles billowing upward, driven by audio. */
fun DrawScope.drawFluidSmoke(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val cx = w / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val bass = bands.take(6).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(20).take(30).average().toFloat().coerceIn(0f, 1f)

    // Dark fading background for trails
    drawRect(Color(0xFF0A0A12).copy(alpha = 0.15f), Offset.Zero, Size(w, h))

    // Spawn new particles on audio
    val spawnRate = (bass * 8f * sens).toInt().coerceIn(0, 6)
    repeat(spawnRate) {
        smokeParticles.add(SmokePart(
            x = cx + (Math.random().toFloat() - 0.5f) * w * 0.6f,
            y = h + 20f,
            vx = (Math.random().toFloat() - 0.5f) * 0.5f * spd,
            vy = -(1f + Math.random().toFloat() * 3f) * spd * (0.5f + bass * 0.5f),
            r = 3f + Math.random().toFloat() * 12f * sc,
            hue = (hueShift + Math.random().toFloat() * 60f) % 360f,
            life = 1f, maxLife = 60f + Math.random().toFloat() * 120f,
        ))
    }

    // Cap particles
    while (smokeParticles.size > 300) smokeParticles.removeAt(0)

    // Update & draw
    val iter = smokeParticles.listIterator()
    while (iter.hasNext()) {
        val p = iter.next()
        p.x += p.vx + sin(frame * 0.02f * spd + p.y * 0.01f) * treble * 2f
        p.y += p.vy
        p.vy *= 0.995f
        p.vx *= 0.995f
        p.r += 0.05f * sc
        p.life -= 0.003f * spd * (1f + treble * 3f)
        if (p.life <= 0f) { iter.remove(); continue }
        val alpha = (p.life * 0.5f).coerceIn(0f, 0.6f)
        drawCircle(Color.hsv(p.hue, 0.6f, 0.5f + bass * 0.3f).copy(alpha = alpha), radius = p.r, center = Offset(p.x, p.y))
    }
}

private data class SmokePart(
    var x: Float, var y: Float, var vx: Float, var vy: Float, var r: Float,
    val hue: Float, var life: Float, val maxLife: Float,
)
private val smokeParticles = mutableListOf<SmokePart>()
