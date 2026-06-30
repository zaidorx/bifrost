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

/** Hexagonal tunnel with neon lines rushing toward camera, warping with music. */
fun DrawScope.drawNeonHexTunnel(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val bass = bands.take(6).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(6).take(20).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF05050A), Offset.Zero, Size(w, h))

    val maxZ = 2000f
    val numRings = 25
    val sides = 6
    val fov = 300f * sc
    val twist = frame * 0.008f * spd
    val speed = 15f + bass * 20f * sens

    fun project(x: Float, y: Float, z: Float): Pair<Float, Float>? {
        if (z < 5f) return null; val scale = fov / (fov + z); return Pair(x * scale + cx, y * scale + cy)
    }

    for (i in 0 until numRings) {
        val ringZ = (i.toFloat() / numRings) * maxZ
        val rz = ringZ - (frame * speed * 0.3f) % maxZ - maxZ / 2f
        if (rz < -fov * 0.8f || rz > maxZ) continue

        val ringR = (min(w, h) * 0.45f) * (1f + rz / maxZ * 0.8f) * sc
        val freqIdx = ((1f - (rz + maxZ / 2f) / maxZ) * n).toInt().coerceIn(0, n - 1)
        val aVal = bands.getOrElse(freqIdx) { 0f }
        val intensity = aVal * sens
        val hue = (rz * 0.08f + twist * 30f + hueShift + frame * 0.5f * spd) % 360f
        val alpha = (1f - (rz + maxZ / 2f) / maxZ).coerceIn(0f, 1f) * (0.15f + intensity * 0.85f)
        val lineW = maxOf(1f, (1.5f + intensity * 5f) * sc)

        val pts = mutableListOf<Pair<Float, Float>>()
        for (sk in 0 until sides) {
            val a = (sk.toFloat() / sides) * 2f * Math.PI.toFloat() + twist + rz * 0.003f
            val r2 = ringR * (1f + sin(rz * 0.01f + frame * 0.02f * spd) * 0.15f * mid)
            val x = cos(a) * r2
            val y = sin(a) * r2
            project(x, y, rz)?.let { pts.add(it) }
        }
        if (pts.size == sides) {
            val path = Path().apply {
                moveTo(pts[0].first, pts[0].second)
                for (sk in 1 until sides) lineTo(pts[sk].first, pts[sk].second)
                close()
            }
            drawPath(path, Color.hsv(hue, 1f, 0.65f).copy(alpha = alpha), style = Stroke(width = lineW, cap = StrokeCap.Round))
        }
    }
}
