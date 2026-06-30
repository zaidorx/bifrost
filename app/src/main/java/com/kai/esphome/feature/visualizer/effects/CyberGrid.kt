package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Cyber grid — perspective grid lines scroll toward viewer, audio-reactive. */
fun DrawScope.drawCyberGrid(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val cx = w / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val bass = bands.take(6).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(20).take(30).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    val fov = 400f * sc; val horizon = h * 0.5f
    val speed = 8f + bass * 20f * sens

    fun project(x: Float, z: Float): Pair<Float, Float>? {
        if (z < 1f) return null; val s = fov / z; return Pair(x * s + cx, -150f * s + horizon)
    }

    // Grid lines
    val numLines = 20
    val spacing = 80f
    for (i in 0 until numLines) {
        val z = ((i.toFloat() / numLines) * 2000f + frame * speed * 0.3f) % 2000f
        val p1 = project(-spacing * 8f, z); val p2 = project(spacing * 8f, z)
        val freqIdx = ((1f - z / 2000f) * n).toInt().coerceIn(0, n - 1)
        val aVal = bands.getOrElse(freqIdx) { 0f }
        val alpha = (1f - z / 2000f).coerceIn(0f, 1f) * (0.2f + aVal * 0.8f * sens)
        val hue = (hueShift + z * 0.05f + frame * 0.3f * spd) % 360f
        if (p1 != null && p2 != null) drawLine(Color.hsv(hue, 1f, 0.7f).copy(alpha = alpha), Offset(p1.first, p1.second), Offset(p2.first, p2.second), strokeWidth = 2f * sc)
    }

    // Vertical lines
    for (i in -8..8) {
        val p = Path()
        for (step in 0..2000 step 50) {
            val z = step.toFloat()
            val pt = project(i * spacing, z + frame * speed * 0.3f % 2000f)
            if (pt != null) { if (step == 0) p.moveTo(pt.first, pt.second) else p.lineTo(pt.first, pt.second) }
        }
        val freqIdx = (kotlin.math.abs(i.toFloat()) / 8f * n * 0.5f).toInt().coerceIn(0, n - 1)
        val aVal = bands.getOrElse(freqIdx) { 0f }
        val hue = (hueShift + i * 20f + frame * 0.3f * spd) % 360f
        drawPath(p, Color.hsv(hue, 1f, 0.5f).copy(alpha = 0.15f + aVal * 0.6f * sens), style = Stroke(width = 1.5f * sc))
    }

    // Scan line
    val scanY = (frame * speed * 0.5f) % h
    drawLine(Color.Cyan.copy(alpha = 0.3f + treble * 0.5f * sens), Offset(0f, scanY), Offset(w, scanY), strokeWidth = 2f)
}
