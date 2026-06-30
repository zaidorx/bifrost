package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * GlowSphere — pulsing wireframe sphere with latitude/longitude lines.
 * Wireframe rotates slowly. Bass pulses radius; mids control line brightness.
 * Multi-pass alpha for glow effect.
 */
fun DrawScope.drawGlowSphere(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    val baseR = minOf(w, h) * 0.28f * sc
    val radius = baseR * (1f + bass * 0.15f * sens)
    val time = frame * 0.015f * spd
    val rotX = time * 0.3f
    val rotY = time * 0.5f

    // Helper: perspective project 3D point to 2D
    fun project(x: Float, y: Float, z: Float): Pair<Float, Float> {
        // Rotate around Y
        val cosY = cos(rotY); val sinY = sin(rotY)
        val rx = x * cosY + z * sinY
        val rz = -x * sinY + z * cosY
        // Rotate around X
        val cosX = cos(rotX); val sinX = sin(rotX)
        val ry = y * cosX - rz * sinX
        val rz2 = y * sinX + rz * cosX
        val scale = 300f / (300f + rz2)
        return Pair(cx + rx * scale * radius, cy + ry * scale * radius)
    }

    val latLines = 8
    val lonLines = 10
    val hue = (200f + hueShift) % 360f
    val bright = (0.4f + mid * 0.4f).coerceIn(0.2f, 1f)
    val alpha = (0.2f + treble * 0.4f).coerceIn(0.1f, 0.8f)
    val color = Color.hsv(hue, 0.8f, bright).copy(alpha = alpha)

    // Latitude lines (horizontal rings)
    for (lat in 0..latLines) {
        val theta = (lat.toFloat() / latLines) * Math.PI.toFloat()
        val path = Path()
        val pts = 20
        for (i in 0..pts) {
            val phi = (i.toFloat() / pts) * 2f * Math.PI.toFloat()
            val x = sin(theta) * cos(phi)
            val y = cos(theta)
            val z = sin(theta) * sin(phi)
            val (px, py) = project(x, y, z)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        val passAlpha = alpha * (1f - (lat.toFloat() / latLines) * 0.3f)
        drawPath(path, color.copy(alpha = passAlpha), style = Stroke(width = 1.5f * sc, cap = StrokeCap.Round))
    }

    // Longitude lines (vertical rings)
    for (lon in 0 until lonLines) {
        val phi = (lon.toFloat() / lonLines) * 2f * Math.PI.toFloat()
        val path = Path()
        val pts = 20
        for (i in 0..pts) {
            val theta = (i.toFloat() / pts) * Math.PI.toFloat()
            val x = sin(theta) * cos(phi)
            val y = cos(theta)
            val z = sin(theta) * sin(phi)
            val (px, py) = project(x, y, z)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        val passAlpha = alpha * (1f - (lon.toFloat() / lonLines) * 0.2f)
        drawPath(path, color.copy(alpha = passAlpha * 0.7f), style = Stroke(width = 1f * sc))
    }

    // Central glow
    drawCircle(color.copy(alpha = alpha * 0.15f), radius = radius * 1.2f, center = Offset(cx, cy))
    drawCircle(Color.White.copy(alpha = 0.1f + bass * 0.2f), radius = radius * 0.3f, center = Offset(cx, cy))
}
