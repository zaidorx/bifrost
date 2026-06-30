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
 * 3D Equalizer — perspective bars with depth layers, bloom glow via alpha stacking.
 * Reimagined from the Three.js original as a pure Canvas 2D effect.
 */
fun DrawScope.drawThreeDEqualizer(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val cx = w / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val bass = bands.take(6).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF080818), Offset.Zero, Size(w, h))

    val barCount = 24
    val depthLayers = 5
    val barW = (w / barCount) * 0.5f * sc
    val gap = (w / barCount) * 0.5f
    val baseH = h * 0.6f
    val perspective = 0.3f

    for (layer in 0 until depthLayers) {
        val layerScale = 1f - layer * 0.15f
        val layerY = h * 0.1f * layer
        val layerAlpha = 0.08f + (1f - layer.toFloat() / depthLayers) * 0.5f

        for (i in 0 until barCount) {
            val bi = (i.toFloat() / barCount * n).toInt().coerceIn(0, n - 1)
            val v = bands.getOrElse(bi) { 0f } * sens
            val barH = v * baseH * layerScale * (1f + bass * 0.3f)
            val x = gap * 0.5f + i * (barW + gap) + layer * 3f * sc
            val y = h - layerY - barH
            val hue = (hueShift + i.toFloat() / barCount * 300f + layer * 10f) % 360f

            val color = Color.hsv(hue, 0.9f, 0.5f + v * 0.4f).copy(alpha = layerAlpha)
            drawRect(color, Offset(x, y), Size(barW * layerScale, barH))

            // Bloom glow — wider, more transparent copy
            if (v > 0.3f) {
                drawRect(color.copy(alpha = layerAlpha * 0.3f), Offset(x - 4f, y - 2f), Size(barW * layerScale + 8f, barH + 4f))
            }
        }
    }

    // Bass pulse ring at bottom
    val pulseR = bass * min(w, h) * 0.15f * sens
    drawCircle(Color.hsv(hueShift, 0.8f, 0.6f).copy(alpha = 0.15f + bass * 0.3f), radius = pulseR, center = Offset(cx, h), style = Stroke(width = 3f * sc))
}
