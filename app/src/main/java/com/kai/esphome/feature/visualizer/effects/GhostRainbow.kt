package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Rainbow spectrum arcs with floating ghost face, driven by bass. */
fun DrawScope.drawGhostRainbow(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val baseR = min(w, h) * 0.18f * sc

    drawRect(Color(0xFF0F172A), Offset.Zero, Size(w, h))

    ghostParticles.forEach { p ->
        p.x += p.sx * 0.001f * spd; p.y += p.sy * 0.001f * spd
        if (p.x < 0f) p.x = 1f; if (p.x > 1f) p.x = 0f
        if (p.y < 0f) p.y = 1f; if (p.y > 1f) p.y = 0f
        drawCircle(Color.White.copy(alpha = p.opacity), radius = p.size, center = Offset(p.x * w, p.y * h))
    }

    val pts = 64; val layerHues = listOf(0f, 30f, 60f, 120f, 240f, 280f); val thick = 8f * sc
    for (layer in layerHues.indices) {
        val hue = (layerHues[layer] + hueShift) % 360f
        val off = (layerHues.size - 1 - layer) * thick
        val path = Path()
        for (i in 0 until pts) {
            val angle = -Math.PI.toFloat() / 2f + (i.toFloat() / (pts - 1)) * Math.PI.toFloat()
            val bi = (i.toFloat() / pts * n * 0.5f).toInt().coerceIn(0, n - 1)
            val amp = bands[bi] * 150f * sens * sin((i.toFloat() / (pts - 1)) * Math.PI.toFloat())
            val r = baseR + amp + off
            if (i == 0) path.moveTo(cx + cos(angle) * r, cy + sin(angle) * r)
            else path.lineTo(cx + cos(angle) * r, cy + sin(angle) * r)
        }
        for (i in pts - 1 downTo 0) {
            val angle = Math.PI.toFloat() / 2f + ((pts - 1 - i).toFloat() / (pts - 1)) * Math.PI.toFloat()
            val bi = (i.toFloat() / pts * n * 0.5f).toInt().coerceIn(0, n - 1)
            val amp = bands[bi] * 150f * sens * sin((i.toFloat() / (pts - 1)) * Math.PI.toFloat())
            val r = baseR + amp + off
            path.lineTo(cx + cos(angle) * r, cy + sin(angle) * r)
        }
        path.close(); drawPath(path, Color.hsv(hue, 1f, 0.5f))
    }

    drawCircle(Color.Black, radius = baseR, center = Offset(cx, cy))
    drawCircle(Color.White, radius = baseR, center = Offset(cx, cy), style = Stroke(width = 4f * sc))

    val bounce = bass * 10f * sc
    drawCircle(Color.White.copy(alpha = 0.9f), radius = 25f * sc, center = Offset(cx, cy + 10f * sc - bounce))
    drawCircle(Color.Black, radius = 4f * sc, center = Offset(cx - 6f * sc, cy + 8f * sc - bounce))
    drawCircle(Color.Black, radius = 5f * sc, center = Offset(cx + 8f * sc, cy + 10f * sc - bounce))
    drawCircle(Color.Black, radius = 2f * sc, center = Offset(cx + 2f * sc, cy + 16f * sc - bounce))
}

private data class GhostPart(var x: Float, var y: Float, val size: Float, val sx: Float, val sy: Float, var opacity: Float)
private val ghostParticles = mutableListOf<GhostPart>().apply {
    repeat(100) { add(GhostPart(Math.random().toFloat(), Math.random().toFloat(), Math.random().toFloat() * 2f + 0.5f, (Math.random().toFloat() - 0.5f) * 2f, (Math.random().toFloat() - 0.5f) * 2f, Math.random().toFloat())) }
}
