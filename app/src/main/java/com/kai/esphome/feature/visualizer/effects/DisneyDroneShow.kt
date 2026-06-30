package com.kai.esphome.feature.visualizer.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.kai.esphome.feature.visualizer.VisualizerSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * DisneyDroneShow — 200+ dots in a dark blue field forming shapes.
 * Dots morph between pre-defined shapes (circle, triangle, star, wave, heart).
 * Shape transitions triggered by bass drops or timer.
 */
fun DrawScope.drawDisneyDroneShow(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050518), Offset.Zero, Size(w, h))

    // Stars
    repeat(40) {
        val sx = (it * 31.7f + 13f) % w
        val sy = (it * 47.3f + 7f) % (h * 0.5f)
        drawCircle(Color.White.copy(alpha = 0.08f + treble * 0.15f), radius = 0.8f, center = Offset(sx, sy))
    }

    // Initialize drone dots
    if (droneDots.isEmpty()) {
        val count = 250
        shapeTemplates.clear()
        // Shape templates as arrays of 2D points normalized to [-1, 1]
        shapeTemplates.add(generateShapePoints(count) { t -> Pair(cos(t * 2f * Math.PI.toFloat()), sin(t * 2f * Math.PI.toFloat())) }) // circle
        shapeTemplates.add(generateShapePoints(count) { t -> // triangle
            val side = (t * 3f).toInt()
            val frac = t * 3f - side
            val a1 = side * 2f * Math.PI.toFloat() / 3f
            val a2 = (side + 1) * 2f * Math.PI.toFloat() / 3f
            Pair(cos(a1) * (1f - frac) + cos(a2) * frac, sin(a1) * (1f - frac) + sin(a2) * frac)
        })
        shapeTemplates.add(generateShapePoints(count) { t -> // star (5-pointed)
            val a = t * 2f * Math.PI.toFloat()
            val r = if ((t * 5f).toInt() % 2 == 0) 1f else 0.4f
            Pair(cos(a) * r, sin(a) * r)
        })
        shapeTemplates.add(generateShapePoints(count) { t -> // wave (sine)
            val x = t * 2f - 1f
            Pair(x, sin(x * Math.PI.toFloat() * 2f) * 0.5f)
        })
        shapeTemplates.add(generateShapePoints(count) { t -> // heart
            val a = t * 2f * Math.PI.toFloat()
            val x = 16f * sin(a).toDouble().let { (it * it * it).toFloat() * 0.04f }
            val y = (13f * cos(a) - 5f * cos(2f * a) - 2f * cos(3f * a) - cos(4f * a)) * 0.03f
            Pair(x, y)
        })

        // Initialize dots at random positions
        for (i in 0 until count) {
            droneDots.add(DroneDot(
                cx + (Math.random().toFloat() - 0.5f) * w * 0.5f,
                cy + (Math.random().toFloat() - 0.5f) * h * 0.5f,
                cx, cy,
            ))
        }
        currentShape = 0
        transitionProgress = 1f
        shapeTimer = 0
    }

    val time = frame * 0.02f * spd

    // Shape transition logic
    shapeTimer++
    val bassHit = bass > 0.5f && bass * sens > 0.4f
    val switchInterval = (300 / spd.coerceAtLeast(0.1f)).toInt()

    if ((shapeTimer > switchInterval || bassHit) && transitionProgress >= 1f) {
        currentShape = (currentShape + 1) % shapeTemplates.size
        transitionProgress = 0f
        shapeTimer = 0
    }
    if (transitionProgress < 1f) {
        transitionProgress = (transitionProgress + 0.02f * spd).coerceAtMost(1f)
    }

    val targetTemplate = shapeTemplates[currentShape]
    val dotScale = minOf(w, h) * 0.32f * sc
    val jitter = treble * 4f * sens

    // Update and draw dots
    for ((i, dot) in droneDots.withIndex()) {
        val (tx, ty) = targetTemplate[i % targetTemplate.size]
        val targetX = cx + tx * dotScale
        val targetY = cy + ty * dotScale

        // Lerp toward target with easing
        val t = (transitionProgress * 0.05f).coerceAtMost(0.1f)
        dot.x += (targetX - dot.x) * t + (Math.random().toFloat() - 0.5f) * jitter
        dot.y += (targetY - dot.y) * t + (Math.random().toFloat() - 0.5f) * jitter

        val dist = kotlin.math.sqrt((dot.x - targetX) * (dot.x - targetX) + (dot.y - targetY) * (dot.y - targetY))
        val alpha = (1f - (dist / dotScale).coerceIn(0f, 0.8f)) * 0.6f + 0.2f

        val hue = (180f + i.toFloat() / droneDots.size * 180f + hueShift + time * 20f) % 360f
        val bright = 0.5f + bass * 0.3f

        drawCircle(
            Color.hsv(hue, 0.9f, bright).copy(alpha = alpha),
            radius = (1.5f + bass * 1.5f) * sc,
            center = Offset(dot.x, dot.y),
        )
    }
}

private typealias ShapeGen = (Float) -> Pair<Float, Float>

private fun generateShapePoints(count: Int, gen: ShapeGen): List<Pair<Float, Float>> {
    return (0 until count).map { i ->
        val t = i.toFloat() / count
        gen(t)
    }
}

private class DroneDot(var x: Float, var y: Float, initX: Float, initY: Float)
private val droneDots = mutableListOf<DroneDot>()
private val shapeTemplates = mutableListOf<List<Pair<Float, Float>>>()
private var currentShape = 0
private var transitionProgress = 1f
private var shapeTimer = 0
