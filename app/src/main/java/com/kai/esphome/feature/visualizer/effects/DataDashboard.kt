package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.min
import kotlin.math.sin

/** Data dashboard — scrolling graphs and metrics panels. */
fun DrawScope.drawDataDashboard(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift

    drawRect(Color(0xFF0A0A14), Offset.Zero, Size(w, h))

    val panels = 3; val gap = 8f; val pw = (w - gap * (panels - 1)) / panels
    val ph = h * 0.35f * sc; val py = h * 0.55f

    for (p in 0 until panels) {
        val px = p * (pw + gap)
        // Panel background
        drawRect(Color(0xFF141428), Offset(px, py), Size(pw, ph))
        drawRect(Color.hsv((hueShift + p * 120f) % 360f, 0.8f, 0.5f).copy(alpha = 0.3f), Offset(px, py), Size(pw, 3f))

        // Graph line
        val path = Path()
        for (i in 0 until 60) {
            val bi = ((i.toFloat() / 60f) * n).toInt().coerceIn(0, n - 1)
            val v = bands.getOrElse(bi) { 0f } * sens
            val x = px + (i.toFloat() / 60f) * pw
            val y = py + ph - v * ph * 0.8f - 10f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Color.hsv((hueShift + p * 120f) % 360f, 0.9f, 0.7f).copy(alpha = 0.8f), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f * sc))
    }

    // Top half — bars
    val barW = (w / 30f).coerceAtLeast(2f)
    for (i in 0 until 30) {
        val bi = (i.toFloat() / 30f * n).toInt().coerceIn(0, n - 1)
        val v = bands.getOrElse(bi) { 0f } * sens
        val x = i * (barW + 2f)
        val barH = v * h * 0.4f
        val hue = (hueShift + i * 12f) % 360f
        drawRect(Color.hsv(hue, 0.9f, 0.6f).copy(alpha = 0.7f), Offset(x, h * 0.45f - barH), Size(barW, barH))
    }

    // Scrolling text lines (visual only)
    val scrollY = (frame * spd * 0.5f) % (h * 0.4f)
    for (line in 0 until 6) {
        val y = scrollY + line * 20f * sc
        if (y > h * 0.4f) continue
        val alpha = 0.1f + (1f - y / (h * 0.4f)) * 0.4f
        drawRect(Color.hsv((hueShift + line * 30f) % 360f, 0.7f, 0.5f).copy(alpha = alpha), Offset(20f, y), Size(w * 0.6f, 2f * sc))
    }
}
