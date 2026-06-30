package com.kai.esphome.feature.visualizer.effects

import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.sin

/**
 * Classic Matrix digital rain — columns of characters falling downward.
 * Audio modulates fall speed and brightness.
 */
fun DrawScope.drawCyberMatrix(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF000000), Offset.Zero, Size(w, h))

    // Initialize columns on first frame
    if (matrixCols.isEmpty()) {
        val colW = 20f * sc
        val colCount = (w / colW).toInt().coerceIn(10, 80)
        for (i in 0 until colCount) {
            val colX = (i.toFloat() / colCount) * w + colW * 0.5f
            val maxLen = 5 + (Math.random().toFloat() * 20).toInt()
            val chars = MutableList(maxLen) { randomChar(Math.random().toFloat()) }
            matrixCols.add(MatrixCol(
                x = colX, speed = 0.5f + Math.random().toFloat() * 1.5f,
                chars = chars, phase = Math.random().toFloat() * 100f,
                dropInterval = 20 + (Math.random().toFloat() * 40).toInt(),
                dropTimer = (Math.random().toFloat() * 60).toInt(),
                maxLen = maxLen,
            ))
        }
    }

    // Track dropped chars for trail effect
    val allDrops = mutableListOf<MatrixDrop>()

    // Update and render each column
    for (col in matrixCols) {
        col.dropTimer++
        val audioSpeed = 1f + bass * 2f * sens
        val changeRate = 0.02f + treble * 0.08f * sens

        if (col.dropTimer >= col.dropInterval / (spd * audioSpeed).coerceAtLeast(0.1f)) {
            col.dropTimer = 0
            // Shift all characters down
            col.chars.add(0, randomChar(treble))
            if (col.chars.size > col.maxLen) {
                // Remove last and add a fading trail drop
                val last = col.chars.removeAt(col.chars.lastIndex)
                allDrops.add(MatrixDrop(col.x, lastY(col, col.chars.size - 1, h, sc), last, 1f))
            }
        }

        // Randomly change some characters (treble-driven)
        for (j in col.chars.indices) {
            if (Math.random() < changeRate) {
                col.chars[j] = randomChar(treble)
            }
        }

        // Draw characters for this column
        val cSize = charSize(sc)
        for (j in col.chars.indices) {
            val charY = (j.toFloat() + 1f) * cSize * 1.2f + sin(col.phase + frame * 0.02f) * 2f
            if (charY < 0f || charY > h + cSize) continue

            val brightness = (0.4f + bass * 0.6f * sens).coerceIn(0f, 1f)
            val alpha = if (j == 0) 1f else (0.2f + (1f - j.toFloat() / col.chars.size) * 0.5f).coerceIn(0.05f, 0.6f)

            val hue = (120f + hueShift + j * 2f) % 360f
            val colorInt = Color.hsv(hue, 0.9f, brightness).copy(alpha = alpha).toArgb()

            drawContext.canvas.nativeCanvas.drawText(
                col.chars[j].toString(), col.x, charY,
                textPaint.apply { this.color = colorInt; this.textSize = cSize }
            )
        }
    }

    // Draw fading trail drops
    val iter = matrixDrops.listIterator()
    while (iter.hasNext()) {
        val d = iter.next()
        d.alpha -= 0.03f
        if (d.alpha <= 0f) { iter.remove(); continue }
        val hue = (120f + hueShift) % 360f
        val colorInt = Color.hsv(hue, 0.9f, 0.3f).copy(alpha = d.alpha).toArgb()
        drawContext.canvas.nativeCanvas.drawText(
            d.char.toString(), d.x, d.y,
            textPaint.apply { this.color = colorInt; this.textSize = charSize(sc) * 0.8f }
        )
    }
    // Add newly dropped chars from this frame
    matrixDrops.addAll(allDrops)
}

private fun charSize(sc: Float): Float = (14f * sc).coerceIn(8f, 30f)

private fun randomChar(treble: Float): Char {
    // Mix of katakana-like and ASCII; higher treble = more variety
    return if (Math.random() < 0.6f) {
        // Katakana range
        (0x30A0 + (Math.random().toFloat() * 96).toInt()).toChar()
    } else {
        // ASCII letters/digits/symbols
        val sets = listOf(
            { (0x30 + (Math.random().toFloat() * 10).toInt()).toChar() }, // 0-9
            { (0x41 + (Math.random().toFloat() * 26).toInt()).toChar() }, // A-Z
            { (0x61 + (Math.random().toFloat() * 26).toInt()).toChar() }, // a-z
        )
        sets[(Math.random().toFloat() * sets.size).toInt()]()
    }
}

private fun lastY(col: MatrixCol, index: Int, h: Float, sc: Float): Float {
    return (index.toFloat() + 1f) * charSize(sc) * 1.2f
}

private val textPaint = Paint().apply { isAntiAlias = true }

private data class MatrixCol(
    val x: Float,
    var speed: Float,
    val chars: MutableList<Char>,
    var phase: Float,
    var dropInterval: Int,
    var dropTimer: Int,
    val maxLen: Int,
)

private data class MatrixDrop(
    val x: Float,
    val y: Float,
    val char: Char,
    var alpha: Float,
)

private val matrixCols = mutableListOf<MatrixCol>()
private val matrixDrops = mutableListOf<MatrixDrop>()
