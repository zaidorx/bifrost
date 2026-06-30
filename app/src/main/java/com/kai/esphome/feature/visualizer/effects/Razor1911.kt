package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.min
import kotlin.math.sin

/** Razor1911-style — cascade of scrolling text columns and glitch bars. */
fun DrawScope.drawRazor1911(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val bass = bands.take(6).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF0A0A0A), Offset.Zero, Size(w, h))
    drawRect(Color(0xFFCC0000), Offset(0f, 0f), Size(w, 3f * sc))
    drawRect(Color(0xFFCC0000), Offset(0f, h - 3f * sc), Size(w, 3f * sc))

    // Glitch bars — horizontal strips displaced by audio
    for (i in 0 until 16) {
        val bi = (i.toFloat() / 16f * n).toInt().coerceIn(0, n - 1)
        val v = bands.getOrElse(bi) { 0f } * sens
        val y = (i.toFloat() / 16f) * h
        val barH = h / 16f
        val hue = (hueShift + i * 22f) % 360f
        val alpha = 0.1f + v * 0.6f
        val offsetX = v * w * 0.1f * sin(frame * 0.1f * spd + i.toFloat())
        drawRect(Color.hsv(hue, 0.8f, 0.4f).copy(alpha = alpha), Offset(offsetX, y), Size(w - kotlin.math.abs(offsetX), barH - 1f))
    }

    // Center logo area
    val cx = w / 2f; val cy = h / 2f
    drawRect(Color(0xFFCC0000).copy(alpha = 0.3f + bass * 0.5f * sens), Offset(cx - 80f * sc, cy - 30f * sc), Size(160f * sc, 60f * sc))
    drawRect(Color(0xFFCC0000), Offset(cx - 82f * sc, cy - 32f * sc), Size(164f * sc, 64f * sc), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f * sc))

    // Scrolling hex text columns
    for (col in 0 until 5) {
        val cx2 = w * 0.1f + col * w * 0.2f
        for (line in 0 until 20) {
            val y = (line * 25f * sc + frame * spd * 2f) % (h * 0.4f) - h * 0.1f
            if (y < 0f || y > h * 0.9f) continue
            val hue = (hueShift + col * 72f) % 360f
            drawRect(Color.hsv(hue, 0.9f, 0.5f).copy(alpha = 0.2f), Offset(cx2, y), Size(15f * sc, 2f * sc))
        }
    }
}
