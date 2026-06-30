package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * FractalOrb — Julia set rendering at lower resolution (80x60 cells).
 * Each cell colored by escape speed. Bass drives iteration count.
 */
fun DrawScope.drawFractalOrb(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF000005), Offset.Zero, Size(w, h))

    val time = frame * 0.01f * spd
    val cols = 80
    val rows = (cols * h / w).toInt().coerceIn(40, 80)
    val cellW = w / cols.toFloat()
    val cellH = h / rows.toFloat()

    // Julia set parameters — orbit around with audio
    val cx = -0.7f + sin(time * 0.3f + bass * 2f) * 0.2f
    val cy = 0.27015f + cos(time * 0.4f + treble * 2f) * 0.1f
    val maxIter = (30 + (bass * 60 * sens).toInt()).coerceIn(8, 120)

    for (row in 0 until rows) {
        for (col in 0 until cols) {
            val zx0 = -1.5f + (col.toFloat() / cols) * 3f
            val zy0 = -1.5f + (row.toFloat() / rows) * 3f

            var zx = zx0
            var zy = zy0
            var iter = 0

            while (iter < maxIter) {
                val zx2 = zx * zx - zy * zy + cx
                val zy2 = 2f * zx * zy + cy
                zx = zx2
                zy = zy2
                if (zx * zx + zy * zy > 4f) break
                iter++
            }

            if (iter < maxIter) {
                val frac = iter.toFloat() / maxIter
                val hue = (frac * 360f + hueShift + bass * 30f) % 360f
                val bright = (0.3f + frac * 0.6f).coerceIn(0f, 1f)
                val alpha = (0.5f + treble * 0.3f).coerceIn(0f, 1f)

                drawRect(
                    Color.hsv(hue, 0.9f, bright).copy(alpha = alpha),
                    Offset(col * cellW, row * cellH),
                    Size(cellW + 0.5f, cellH + 0.5f),
                )
            }
        }
    }
}
