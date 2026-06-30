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
 * FestivalStage — 2D side-view festival stage with LED pillars and spotlights.
 * Pillars pulse with bass; spotlights sweep with mids.
 */
fun DrawScope.drawFestivalStage(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    val time = frame * 0.02f * spd
    val groundY = h - 20f * sc

    // Ground
    drawLine(Color(0xFF222244), Offset(0f, groundY), Offset(w, groundY), strokeWidth = 1f)

    // ─── Pillars (3 symmetric pairs) ───
    val pillarPositions = listOf(-0.35f, -0.2f, -0.05f, 0.05f, 0.2f, 0.35f)
    val pillarW = 18f * sc
    val pillarH = (80f + bass * 40f * sens) * sc

    for ((i, pOff) in pillarPositions.withIndex()) {
        val px = cx + pOff * w
        val py = groundY - pillarH
        val hue = (240f + i * 20f + hueShift + bass * 10f) % 360f
        val bright = 0.3f + bass * 0.5f * (1f - kotlin.math.abs(pOff))
        val alpha = 0.4f + treble * 0.3f

        // LED edge glow
        drawRect(Color.hsv(hue, 0.8f, bright).copy(alpha = alpha * 0.8f), Offset(px, py), Size(pillarW, pillarH))
        drawRect(Color.hsv(hue, 0.6f, 1f).copy(alpha = alpha), Offset(px, py), Size(2f * sc, pillarH))
        drawRect(Color.hsv(hue, 0.6f, 1f).copy(alpha = alpha), Offset(px + pillarW - 2f * sc, py), Size(2f * sc, pillarH))

        // Decorative horizontal LED bars
        for (bar in 0 until 4) {
            val barY = py + (bar.toFloat() / 4f) * pillarH
            val barBright = (0.3f + sin(time + i + bar * 0.5f) * 0.3f + bass * 0.3f).coerceIn(0f, 1f)
            drawRect(Color.hsv(hue, 0.7f, barBright).copy(alpha = alpha), Offset(px, barY), Size(pillarW, 2f * sc))
        }
    }

    // ─── Center DJ booth ───
    val boothW = 50f * sc
    val boothH = 40f * sc
    val boothY = groundY - boothH
    drawRect(Color.hsv(300f + hueShift, 0.4f, 0.2f).copy(alpha = 0.5f), Offset(cx - boothW / 2f, boothY), Size(boothW, boothH))

    // Booth screen
    val screenW = 30f * sc
    val screenH = 15f * sc
    val screenAlpha = 0.2f + bass * 0.5f
    drawRect(Color.hsv(180f + hueShift, 0.8f, 0.5f).copy(alpha = screenAlpha), Offset(cx - screenW / 2f, boothY + 5f * sc), Size(screenW, screenH))

    // ─── Spotlights (conic beams from top) ───
    val spotCount = 4
    for (i in 0 until spotCount) {
        val sweep = sin(time * (0.3f + i * 0.15f) + mid * 0.5f * sens) * 0.4f
        val spotX = cx + (i.toFloat() / (spotCount - 1) - 0.5f) * w * 0.6f + sweep * w * 0.15f
        val hue = (200f + i * 40f + hueShift) % 360f

        // Spotlight beam as triangle with alpha gradient
        val beamPath = Path().apply {
            moveTo(spotX, 0f)
            lineTo(spotX - 30f * sc, groundY)
            lineTo(spotX + 30f * sc, groundY)
            close()
        }
        val beamAlpha = (0.03f + mid * 0.1f * sens * (1f - i * 0.15f)).coerceIn(0f, 0.15f)
        drawPath(beamPath, Color.hsv(hue, 0.8f, 0.7f).copy(alpha = beamAlpha))

        // Spotlight head glow
        drawCircle(Color.hsv(hue, 0.8f, 1f).copy(alpha = 0.2f + mid * 0.3f), radius = 6f * sc, center = Offset(spotX, 0f))
    }

    // ─── Top truss ───
    drawLine(Color(0xFF444466).copy(alpha = 0.5f), Offset(0f, 0f), Offset(w, 0f), strokeWidth = 3f * sc)

    // Small lights on truss
    for (i in 0 until 12) {
        val lx = (i.toFloat() / 11f) * w
        val hue = (i * 30f + hueShift + time * 40f) % 360f
        drawCircle(Color.hsv(hue, 0.9f, 0.8f).copy(alpha = 0.3f + treble * 0.3f), radius = 2f * sc, center = Offset(lx, -2f))
    }
}
