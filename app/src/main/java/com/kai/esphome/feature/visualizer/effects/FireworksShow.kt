package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * Fireworks show — particle bursts launched on bass hits, trailing sparks.
 * Reimagined from the Three.js original as 2D particles.
 */
fun DrawScope.drawFireworksShow(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val cx = w / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val bass = bands.take(6).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(20).take(30).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF05051A), Offset.Zero, Size(w, h))

    // Launch new firework on bass
    if (bass * sens > 0.4f && Math.random() < bass * 2f) {
        val x = cx + (Math.random().toFloat() - 0.5f) * w * 0.6f
        fireworkParticles.add(FireworkBurst(x, h - 10f, hueShift, true))
    }

    // Update and draw burst particles
    val iter = fireworkParticles.listIterator()
    while (iter.hasNext()) {
        val burst = iter.next()
        // Explosion phase
        if (!burst.exploded) {
            burst.vy -= 0.3f * spd
            burst.y += burst.vy; burst.x += burst.vx
            burst.life++
            if (burst.life > 30f + Math.random().toFloat() * 20f) {
                burst.exploded = true
                burst.life = 0f
                val hue = burst.hue
                val count = 20 + (Math.random().toFloat() * 30).toInt()
                repeat(count) {
                    val a = Math.random().toFloat() * 2f * Math.PI.toFloat()
                    val speed = 1f + Math.random().toFloat() * 4f * sc * spd
                    fwSparks.add(FwSpark(burst.x, burst.y, cos(a) * speed, sin(a) * speed, (hue + Math.random().toFloat() * 60f) % 360f, 1f, 40f + Math.random().toFloat() * 60f))
                }
                iter.remove(); continue
            }
            drawCircle(Color.hsv(burst.hue, 0.9f, 0.8f), radius = 3f * sc, center = Offset(burst.x, burst.y))
        }
    }

    // Sparks
    val sparkIter = fwSparks.listIterator()
    while (sparkIter.hasNext()) {
        val s2 = sparkIter.next()
        s2.x += s2.vx; s2.y += s2.vy
        s2.vy += 0.02f * sc // gravity
        s2.vx *= 0.98f; s2.vy *= 0.98f
        s2.life++
        if (s2.life >= s2.maxLife) { sparkIter.remove(); continue }
        val alpha = (1f - s2.life / s2.maxLife).coerceIn(0f, 1f)
        drawCircle(Color.hsv(s2.hue, 0.9f, 0.7f).copy(alpha = alpha), radius = 1.5f * sc, center = Offset(s2.x, s2.y))
    }

    // Twinkle stars
    repeat(3) {
        val angle = Math.random().toFloat() * 2f * Math.PI.toFloat()
        val r = Math.random().toFloat() * minOf(w, h) * 0.4f
        drawCircle(Color.White.copy(alpha = 0.1f + treble * 0.5f), radius = 1f, center = Offset(cx + cos(angle) * r, h * 0.2f + sin(angle) * r))
    }
}

private data class FireworkBurst(var x: Float, var y: Float, val hue: Float, var exploded: Boolean = false, var vx: Float = (Math.random().toFloat() - 0.5f) * 2f, var vy: Float = -8f - Math.random().toFloat() * 4f, var life: Float = 0f)
private data class FwSpark(var x: Float, var y: Float, var vx: Float, var vy: Float, val hue: Float, var life: Float, val maxLife: Float)
private val fireworkParticles = mutableListOf<FireworkBurst>()
private val fwSparks = mutableListOf<FwSpark>()
