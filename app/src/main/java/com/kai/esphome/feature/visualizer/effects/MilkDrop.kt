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

/**
 * MilkDrop-style — waveform warping with feedback trails and organic color morphing.
 * Reimagined from Three.js as a Canvas 2D feedback + displacement effect.
 */
fun DrawScope.drawMilkDrop(bands: FloatArray, waveForm: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val bass = bands.take(6).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(20).take(30).average().toFloat().coerceIn(0f, 1f)

    // Fade trail
    drawRect(Color(0xFF050510).copy(alpha = 0.08f), Offset.Zero, Size(w, h))

    // Central morphing shape — influenced by waveform
    val baseR = min(w, h) * 0.2f * sc
    val pts = 40
    val path = Path()
    for (i in 0 until pts) {
        val angle = (i.toFloat() / pts) * 2f * Math.PI.toFloat()
        val bi = (i.toFloat() / pts * n).toInt().coerceIn(0, n - 1)
        val v = bands.getOrElse(bi) { 0f } * sens
        val wobble = 1f + v * 0.5f + sin(angle * 3f + frame * 0.03f * spd) * 0.1f * treble
        val r = baseR * wobble
        val x = cx + cos(angle) * r
        val y = cy + sin(angle) * r
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()

    val hue = (hueShift + frame * 0.2f * spd) % 360f
    drawPath(path, Color.hsv(hue, 0.8f, 0.5f).copy(alpha = 0.2f + bass * 0.5f))
    drawPath(path, Color.hsv((hue + 180f) % 360f, 0.9f, 0.7f), style = Stroke(width = 2f * sc))

    // Waveform ring
    val wavePath = Path()
    for (i in waveForm.indices) {
        val angle = (i.toFloat() / waveForm.size) * 2f * Math.PI.toFloat()
        val wf = waveForm[i] * 0.3f
        val r = baseR * 1.5f + wf * baseR * sens
        val x = cx + cos(angle) * r
        val y = cy + sin(angle) * r
        if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
    }
    wavePath.close()
    drawPath(wavePath, Color.hsv((hue + 60f) % 360f, 1f, 0.8f).copy(alpha = 0.6f), style = Stroke(width = 3f * sc))

    // Particle burst on treble
    if (treble > 0.2f && Math.random() < treble * 2f) {
        repeat(5) {
            val a = Math.random().toFloat() * 2f * Math.PI.toFloat()
            milkParticles.add(MilkPart(
                cx + cos(a) * baseR * 0.5f, cy + sin(a) * baseR * 0.5f,
                cos(a) * (1f + Math.random().toFloat() * 3f) * spd,
                sin(a) * (1f + Math.random().toFloat() * 3f) * spd,
                (hue + Math.random().toFloat() * 120f) % 360f,
                1f, 30f + Math.random().toFloat() * 40f,
            ))
        }
    }
    val pIter = milkParticles.listIterator()
    while (pIter.hasNext()) {
        val p = pIter.next()
        p.x += p.vx; p.y += p.vy; p.life++
        p.vx *= 0.97f; p.vy *= 0.97f
        if (p.life >= p.maxLife) { pIter.remove(); continue }
        val alpha = (1f - p.life / p.maxLife).coerceIn(0f, 0.8f)
        drawCircle(Color.hsv(p.hue, 0.9f, 0.7f).copy(alpha = alpha), radius = 3f * sc, center = Offset(p.x, p.y))
    }

    // Bass ring pulse
    drawCircle(Color.hsv(hue, 1f, 0.6f).copy(alpha = 0.1f + bass * 0.4f), radius = baseR * 1.8f * (1f + bass * 0.3f), center = Offset(cx, cy), style = Stroke(width = 1.5f * sc))
}

private data class MilkPart(var x: Float, var y: Float, var vx: Float, var vy: Float, val hue: Float, var life: Float, val maxLife: Float)
private val milkParticles = mutableListOf<MilkPart>()
