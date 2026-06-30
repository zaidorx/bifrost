package com.kai.esphome.feature.visualizer.effects

import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.min

/**
 * Audio Debug — split-screen debug overlay showing spectrum (top) + waveform (bottom).
 * Peak-hold lines on spectrum. Readout of bass/mid/treble energy levels.
 */
fun DrawScope.drawAudioDebug(
    bands: FloatArray,
    waveform: FloatArray,
    n: Int,
    frame: Int,
    s: VisualizerSettings,
) {
    val w = size.width; val h = size.height
    val sens = s.sensitivity; val sc = s.scale

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(32).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF0A0A14), Offset.Zero, Size(w, h))

    // ─── Top half: Frequency spectrum ───
    val topH = h * 0.55f
    val barW = (w / n) * 0.7f
    val barGap = (w / n) * 0.3f

    // Update peak holds (decay slowly)
    if (peaksArray.size != n) {
        peaksArray.clear()
        for (i in 0 until n) peaksArray.add(0f)
    }
    for (i in 0 until n) {
        val peak = peaksArray[i]
        peaksArray[i] = maxOf(bands[i], peak - PEAK_DECAY)
    }

    for (i in 0 until n) {
        val v = bands[i]
        val x = i * (barW + barGap) + barGap / 2f
        val barH = v * topH * 0.9f
        val hue = (200f + (i.toFloat() / n) * 160f) % 360f
        drawRect(Color.hsv(hue, 0.8f, 0.6f), Offset(x, topH - barH), Size(barW, barH))

        // Peak hold line
        val peakY = topH - peaksArray[i] * topH * 0.9f
        drawLine(Color.White.copy(alpha = 0.6f), Offset(x, peakY), Offset(x + barW, peakY), strokeWidth = 2f)
    }

    // Axis line
    drawLine(Color(0xFF333355), Offset(0f, topH), Offset(w, topH), strokeWidth = 1f)

    // ─── Bottom half: Waveform ───
    val waveTop = topH + 5f
    val waveH = h - waveTop - 5f
    val midY = waveTop + waveH / 2f
    val waveLen = waveform.size

    // Center line
    drawLine(Color(0xFF333355), Offset(0f, midY), Offset(w, midY), strokeWidth = 1f)

    // Waveform path
    val sliceW = w / waveLen.toFloat()
    for (p in 0 until 3) {
        val path = androidx.compose.ui.graphics.Path()
        val width = listOf(24f, 10f, 3f)[p]
        val alpha = listOf(0.08f, 0.2f, 0.5f)[p]
        for (i in waveform.indices) {
            val v = waveform[i] * 0.5f + 0.5f // -1..+1 → 0..1
            val y = midY + (v - 0.5f) * waveH * 0.9f
            val x = i * sliceW
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Color.Cyan.copy(alpha = alpha), style = Stroke(width = width, cap = StrokeCap.Round))
    }

    // ─── Text overlay: bass/mid/treble readout ───
    val textPaint = dbgPaint
    val lblPaint = dbgLabelPaint
    val labelH = 14f * sc

    // Top-left: Energy readout
    val leftX = 8f
    drawContext.canvas.nativeCanvas.drawText("Debug", leftX, labelH, lblPaint.apply { color = 0xFF888888.toInt() })
    drawContext.canvas.nativeCanvas.drawText(
        "Bass: ${(bass * 100).toInt()}%", leftX, labelH * 2.5f,
        textPaint.apply { color = android.graphics.Color.rgb((bass * 255).toInt(), 100, 255) }
    )
    drawContext.canvas.nativeCanvas.drawText(
        "Mid:  ${(mid * 100).toInt()}%", leftX, labelH * 4f,
        textPaint.apply { color = android.graphics.Color.rgb(100, (mid * 255).toInt(), 255) }
    )
    drawContext.canvas.nativeCanvas.drawText(
        "High: ${(treble * 100).toInt()}%", leftX, labelH * 5.5f,
        textPaint.apply { color = android.graphics.Color.rgb(255, 100, (treble * 255).toInt()) }
    )

    // Top-right: bands
    val rightX = w - 80f
    drawContext.canvas.nativeCanvas.drawText(
        "Bands: $n", rightX, labelH,
        textPaint.apply { color = 0xFFAAAAAA.toInt() }
    )
    drawContext.canvas.nativeCanvas.drawText(
        "Frame: $frame", rightX, labelH * 2.5f,
        textPaint.apply { color = 0xFFAAAAAA.toInt() }
    )

    // Spectrum labels (every 10 bands)
    for (i in 0 until n step 10) {
        val x = i * (barW + barGap) + barGap / 2f
        drawContext.canvas.nativeCanvas.drawText(
            "$i", x, topH - 4f,
            lblPaint.apply { color = 0xFF666666.toInt() }
        )
    }
}

private const val PEAK_DECAY = 0.015f
private val peaksArray = mutableListOf<Float>()

private val dbgPaint = Paint().apply { isAntiAlias = true; textSize = 24f }
private val dbgLabelPaint = Paint().apply { isAntiAlias = true; textSize = 14f }
