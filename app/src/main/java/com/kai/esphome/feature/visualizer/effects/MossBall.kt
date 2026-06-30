package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * MossBall — fuzzy organic sphere with audio-reactive moss strands.
 * 300+ short lines radiating from a central sphere using Fibonacci sphere distribution.
 * Bass drives strand length; beat pulses the core.
 */
fun DrawScope.drawMossBall(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF06060E), Offset.Zero, Size(w, h))

    val baseR = minOf(w, h) * 0.2f * sc
    val pulseR = baseR * (1f + bass * 0.12f * sens)
    val time = frame * 0.02f * spd

    // Generate Fibonacci sphere vertices once
    if (mossAngles.isEmpty()) {
        val count = 300
        val phi = Math.PI * (3f - kotlin.math.sqrt(5f)) // golden angle in radians
        for (i in 0 until count) {
            val y = 1f - (i.toFloat() / (count - 1)) * 2f
            val radius = kotlin.math.sqrt(1f - y * y)
            val theta = phi.toFloat() * i
            mossAngles.add(Triple(radius * cos(theta), y, radius * sin(theta)))
        }
    }

    // Draw moss strands
    val strandLenBase = (pulseR * 0.3f).coerceAtLeast(10f)
    val wind = sin(time * 0.5f) * bass * 0.5f * sens

    for ((dx, dy, dz) in mossAngles) {
        val strandLen = strandLenBase * (0.5f + 0.5f * sin(dy * 5f + time * (1f + bass) + dz * 3f))
            .let { it * (1f + bass * 0.8f * sens) }

        // Wind displacement
        val windDx = wind * sin(dz * 3f + time * 0.7f) * 5f
        val windDy = wind * cos(dx * 4f + time * 0.6f) * 5f

        val ex = cx + dx * (pulseR + strandLen) + windDx
        val ey = cy + dy * (pulseR + strandLen) + windDy
        val sx = cx + dx * pulseR
        val sy = cy + dy * pulseR

        val hue = (dy * 60f + dz * 30f + hueShift + time * 10f) % 360f
        val bright = (0.4f + treble * 0.3f + bass * 0.3f).coerceIn(0.2f, 1f)
        val alpha = (0.3f + 0.7f * (1f - strandLen / (strandLenBase * 2f))).coerceIn(0.1f, 0.9f)

        drawLine(
            Color.hsv(hue, 0.8f, bright).copy(alpha = alpha),
            Offset(sx, sy), Offset(ex, ey),
            strokeWidth = (1f + bass * 2f).coerceAtLeast(0.5f),
        )
    }

    // Central pulsing sphere (multi-pass glow)
    val coreR = pulseR * 0.5f
    val glowR = pulseR * 0.8f

    drawCircle(Color.hsv((hueShift + 200f) % 360f, 0.6f, 0.3f).copy(alpha = 0.15f), radius = glowR * 1.5f, center = Offset(cx, cy))
    drawCircle(Color.hsv((hueShift + 200f) % 360f, 0.5f, 0.5f).copy(alpha = 0.3f), radius = glowR, center = Offset(cx, cy))
    drawCircle(Color.hsv((hueShift + 200f) % 360f, 0.4f, 0.8f).copy(alpha = 0.6f), radius = coreR, center = Offset(cx, cy))
    drawCircle(Color.White.copy(alpha = 0.2f + bass * 0.3f), radius = coreR * 0.5f, center = Offset(cx, cy))
}

private val mossAngles = mutableListOf<Triple<Float, Float, Float>>()
