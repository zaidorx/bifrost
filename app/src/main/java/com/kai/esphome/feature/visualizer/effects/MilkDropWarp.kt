package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * MilkDropWarp — framebuffer feedback warp simulated via multi-layer sine displacement.
 * Spectrum bars in the center with layered trailing echoes that rotate/warp over time.
 */
fun DrawScope.drawMilkDropWarp(
    bands: FloatArray,
    waveform: FloatArray,
    n: Int,
    frame: Int,
    s: VisualizerSettings,
) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    val time = frame * 0.03f * spd

    // ─── Feedback layers (simulated via stored echo paths) ───
    val echoCount = 5

    // Store current audio-driven parameters
    if (milkdropEchos.isEmpty()) {
        for (i in 0 until echoCount) {
            milkdropEchos.add(MilkEcho(0f, 0f, listOf(), listOf()))
        }
        milkdropFrame = 0
    }

    milkdropFrame++

    // Every few frames, capture echo data
    if (milkdropFrame % 4 == 0) {
        // Shift echoes
        val newBars = bands.mapIndexed { i, v ->
            Pair((i.toFloat() / n) * w, cy + (v - 0.5f) * h * 0.3f)
        }
        val newWave = waveform.mapIndexed { i, v ->
            val x = (i.toFloat() / waveform.size) * w
            val y = cy + v * h * 0.3f
            Pair(x, y)
        }
        for (i in echoCount - 1 downTo 1) {
            milkdropEchos[i] = milkdropEchos[i - 1]
        }
        val hue = (time * 40f + hueShift) % 360f
        milkdropEchos[0] = MilkEcho(hue, 1f, newBars, newWave)
    }

    // Draw echoes with decreasing alpha and increasing rotation/scale
    val baseHue = (time * 40f + hueShift) % 360f

    for ((echoIdx, echo) in milkdropEchos.withIndex()) {
        if (echo.bars.isEmpty()) continue
        val echoFrac = echoIdx.toFloat() / echoCount
        val alpha = (1f - echoFrac) * 0.2f * (0.3f + treble * 0.5f)
        val rot = echoFrac * sin(time * 0.5f + echoIdx) * 0.3f
        val scale = 1f - echoFrac * 0.3f

        val hue = (baseHue + echoIdx * 40f) % 360f
        val color = Color.hsv(hue, 0.8f, 0.6f).copy(alpha = alpha)

        // Draw echo bars (rotated around center)
        for ((px, py) in echo.bars) {
            val rx = cx + (px - cx) * cos(rot) - (py - cy) * sin(rot)
            val ry = cy + (px - cx) * sin(rot) + (py - cy) * cos(rot)
            drawCircle(color, radius = 2f * sc * scale, center = Offset(rx, ry))
        }

        // Draw echo waveform
        if (echo.wave.size > 1) {
            val wavePath = Path()
            for ((idx, pt) in echo.wave.withIndex()) {
                val (wx, wy) = pt
                val rx2 = cx + (wx - cx) * cos(rot) - (wy - cy) * sin(rot)
                val ry2 = cy + (wx - cx) * sin(rot) + (wy - cy) * cos(rot)
                if (idx == 0) wavePath.moveTo(rx2, ry2) else wavePath.lineTo(rx2, ry2)
            }
            drawPath(wavePath, color.copy(alpha = alpha * 0.3f), style = Stroke(width = 1.5f * sc))
        }
    }

    // ─── Live spectrum bars ───
    val barW = (w / n * 0.6f).coerceAtLeast(1f)
    for (i in 0 until n) {
        val v = bands[i]
        val x = (i.toFloat() / n) * w + barW * 0.2f
        val barH = v * h * 0.3f
        val hue = (baseHue + i * 2f) % 360f
        drawRect(Color.hsv(hue, 0.9f, 0.6f), Offset(x, cy - barH / 2f), Size(barW, barH))
    }

    // ─── Live waveform ───
    val wfPath = Path()
    for (i in waveform.indices) {
        val x = (i.toFloat() / waveform.size) * w
        val y = cy + waveform[i] * h * 0.3f
        if (i == 0) wfPath.moveTo(x, y) else wfPath.lineTo(x, y)
    }
    drawPath(wfPath, Color.hsv((baseHue + 180f) % 360f, 1f, 0.8f).copy(alpha = 0.5f), style = Stroke(width = 2f * sc))

    // ─── Warp ring (bass-driven) ───
    val ringR = (50f + bass * 80f * sens) * sc
    val ringHue = (baseHue + 90f) % 360f
    drawCircle(Color.hsv(ringHue, 0.9f, 0.7f).copy(alpha = 0.15f + bass * 0.2f), radius = ringR, center = Offset(cx, cy))
    drawCircle(Color.hsv(ringHue, 0.7f, 1f).copy(alpha = 0.1f + bass * 0.15f), radius = ringR * 0.8f, center = Offset(cx, cy), style = Stroke(width = 2f * sc))
}

private data class MilkEcho(val hue: Float, val alpha: Float, val bars: List<Pair<Float, Float>>, val wave: List<Pair<Float, Float>>)
private val milkdropEchos = mutableListOf<MilkEcho>()
private var milkdropFrame = 0
