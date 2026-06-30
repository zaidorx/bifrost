package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * DataCloud — 50–80 floating particles arranged in a cloud shape, with connections.
 * Particles pulse outward on bass; lines connect nearby particles.
 */
fun DrawScope.drawDataCloud(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    // Initialize particles as multiple cloud clusters
    if (cloudParticles.isEmpty()) {
        val count = 70
        for (i in 0 until count) {
            // 5 overlapping spherical clusters
            val cluster = i / (count / 5)
            val clusterAngle = cluster * 1.2f
            val clusterR = 30f + Math.random().toFloat() * 50f
            val theta = Math.random().toFloat() * 2f * Math.PI.toFloat()
            val phi = Math.random().toFloat() * Math.PI.toFloat()
            val r = 40f + Math.random().toFloat() * 60f
            cloudParticles.add(DataPart(
                baseX = cos(theta) * r + cos(clusterAngle) * clusterR,
                baseY = sin(theta) * r * 0.7f + sin(clusterAngle) * clusterR * 0.5f,
                z = Math.random().toFloat() * 60f - 30f,
                hue = 120f + Math.random().toFloat() * 120f,
            ))
        }
    }

    val time = frame * 0.01f * spd
    val pulse = 1f + bass * 0.5f * sens
    val connDist = 80f * sc

    // Draw connections first (behind particles)
    for (i in cloudParticles.indices) {
        for (j in i + 1 until cloudParticles.size) {
            val pi = cloudParticles[i]
            val pj = cloudParticles[j]
            val dx = (pi.baseX * pulse + sin(time + pi.z * 0.1f) * 10f) -
                     (pj.baseX * pulse + sin(time * 1.1f + pj.z * 0.1f) * 10f)
            val dy = (pi.baseY * pulse + cos(time * 0.9f + pi.z * 0.1f) * 10f) -
                     (pj.baseY * pulse + cos(time * 1.2f + pj.z * 0.1f) * 10f)
            val dist = kotlin.math.sqrt(dx * dx + dy * dy)
            if (dist < connDist) {
                val alpha = (1f - dist / connDist) * 0.15f * treble
                drawLine(
                    Color.hsv((pi.hue + hueShift) % 360f, 0.7f, 0.6f).copy(alpha = alpha),
                    Offset(cx + pi.baseX * pulse + sin(time + pi.z * 0.1f) * 10f,
                           cy + pi.baseY * pulse + cos(time * 0.9f + pi.z * 0.1f) * 10f),
                    Offset(cx + pj.baseX * pulse + sin(time * 1.1f + pj.z * 0.1f) * 10f,
                           cy + pj.baseY * pulse + cos(time * 1.2f + pj.z * 0.1f) * 10f),
                    strokeWidth = 0.5f,
                )
            }
        }
    }

    // Draw particles
    for (p in cloudParticles) {
        val px = cx + p.baseX * pulse + sin(time + p.z * 0.1f) * 10f
        val py = cy + p.baseY * pulse + cos(time * 0.9f + p.z * 0.1f) * 10f
        val size = (2f + bass * 3f * sens + treble * 2f) * sc
        val color = Color.hsv((p.hue + hueShift) % 360f, 0.9f, 0.7f).copy(alpha = 0.5f + treble * 0.3f)
        drawCircle(color, radius = size, center = Offset(px, py))
        drawCircle(Color.hsv((p.hue + hueShift) % 360f, 0.5f, 1f).copy(alpha = 0.3f), radius = size * 0.5f, center = Offset(px, py))
    }
}

private data class DataPart(val baseX: Float, val baseY: Float, val z: Float, val hue: Float)
private val cloudParticles = mutableListOf<DataPart>()
