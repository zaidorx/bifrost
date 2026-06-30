package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.sin

/**
 * CyberCity — 2D perspective city skyline scrolling horizontally.
 * Building heights random, windows are lit rectangles. Bass drives scroll speed.
 */
fun DrawScope.drawCyberCity(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF0A0A1A), Offset.Zero, Size(w, h))

    // Stars
    repeat(30) {
        val sx = ((it * 137.5f + 50) % w)
        val sy = (sin(it * 1.3f) * 0.5f + 0.5f) * h * 0.3f
        drawCircle(Color.White.copy(alpha = 0.1f + treble * 0.2f), radius = 1f, center = Offset(sx, sy))
    }

    // Generate buildings once
    if (cityBuildings.isEmpty()) {
        for (i in 0 until 50) {
            val bw = 15f + Math.random().toFloat() * 35f
            val bh = 40f + Math.random().toFloat() * 200f
            cityBuildings.add(CityBldg(bw, bh, (30f + Math.random().toFloat() * 60f).toInt()))
        }
    }

    val scrollSpeed = (0.5f + bass * 1.5f * sens) * spd
    val scrollOff = (frame * scrollSpeed) % (w + 200f)

    // Draw buildings
    for ((i, b) in cityBuildings.withIndex()) {
        val bw = b.w * sc
        val bh = b.h * sc * (0.7f + bass * 0.3f * sens)
        val bx = (i * 60f * sc - scrollOff + 2000f) % (w + 200f) - 100f
        val by = h - bh

        // Building body
        val bHue = (220f + i * 5f + hueShift) % 360f
        drawRect(Color.hsv(bHue, 0.3f, 0.2f + mid * 0.2f), Offset(bx, by), Size(bw, bh))

        // Windows
        val windowRows = (bh / 15f).toInt().coerceAtLeast(1)
        val windowCols = (bw / 12f).toInt().coerceAtLeast(1)
        val ww = 4f; val wh = 6f
        for (row in 0 until windowRows) {
            for (col in 0 until windowCols) {
                val wx = bx + 3f + col * (ww + 4f)
                val wy = by + 4f + row * (wh + 5f)
                val lit = sin(b.windowSeed + row * 0.5f + col * 0.3f + frame * 0.02f * b.windowSeed) > 0.2f
                if (lit) {
                    val wAlpha = (0.3f + treble * 0.4f).coerceIn(0f, 1f)
                    val wHue = (50f + hueShift + col * 10f) % 360f
                    drawRect(Color.hsv(wHue, 0.5f, 0.9f).copy(alpha = wAlpha), Offset(wx, wy), Size(ww, wh))
                }
            }
        }
    }

    // Ground line
    drawLine(Color(0xFF334466), Offset(0f, h - 2f), Offset(w, h - 2f), strokeWidth = 2f)
}

private data class CityBldg(val w: Float, val h: Float, val windowSeed: Int)
private val cityBuildings = mutableListOf<CityBldg>()
