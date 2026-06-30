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
 * TrailsStream — colorful particle streaks flowing toward the viewer in perspective.
 * Each trail is a chain of dots with decreasing width toward the tail.
 */
fun DrawScope.drawTrailsStream(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(24).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    // Vanishing point at center-top (perspective)
    val vx = cx
    val vy = h * 0.15f

    // Spawn new trails based on bass
    val spawnRate = (1 + (bass * 4 * sens).toInt()).coerceAtLeast(1)
    val trailColors = listOf(180f, 200f, 240f, 280f, 30f) // blue, cyan, purple, orange
    repeat(spawnRate) {
        if (trails.size < 40) {
            val startX = cx + (Math.random().toFloat() - 0.5f) * w * 1.2f
            val startY = h + 20f
            val hue = (trailColors[(trails.size % trailColors.size)] + hueShift) % 360f
            val speed = (2f + Math.random().toFloat() * 3f) * spd
            val pts = MutableList(12) {
                Pair(startX + (Math.random().toFloat() - 0.5f) * 20f, startY)
            }
            trails.add(Trail(pts, hue, speed))
        }
    }

    val time = frame * 0.02f * spd

    // Update and draw trails
    val trailIter = trails.listIterator()
    while (trailIter.hasNext()) {
        val trail = trailIter.next()

        // Add new point at front (closer to vanishing point)
        val lastPt = trail.points.first()
        val flowSpeed = trail.speed * (0.5f + bass * 0.5f * sens)
        val dx = (vx - lastPt.first) * 0.02f * flowSpeed
        val dy = (vy - lastPt.second) * 0.02f * flowSpeed
        val newX = lastPt.first + dx + (Math.random().toFloat() - 0.5f) * 4f * spd * treble
        val newY = lastPt.second + dy

        trail.points.add(0, Pair(newX, newY))
        if (trail.points.size > 15) {
            trail.points.removeAt(trail.points.lastIndex)
        }

        // Remove if fully off-screen
        val last = trail.points.last()
        if (last.second < -20f || last.first < -100f || last.first > w + 100f) {
            if (trail.points.size < 3) {
                trailIter.remove()
                continue
            }
        }

        // Draw as a connected path with decreasing width
        if (trail.points.size >= 2) {
            val path = Path()
            for ((i, pt) in trail.points.withIndex()) {
                val frac = i.toFloat() / trail.points.size
                val px = pt.first
                val py = pt.second
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }

            // Multi-pass for glow
            val alpha = (0.4f + treble * 0.4f * sens).coerceIn(0.05f, 0.8f)
            val color = Color.hsv((trail.hue + sin(time + trail.speed) * 20f) % 360f, 0.9f, 0.7f)
            val widths = listOf(8f, 3f, 1f)
            val alphas = listOf(0.05f, 0.15f, alpha)
            for (p in widths.indices) {
                drawPath(path, color.copy(alpha = alphas[p] * alpha), style = Stroke(width = widths[p] * sc))
            }
        }
    }
}

private data class Trail(val points: MutableList<Pair<Float, Float>>, val hue: Float, val speed: Float)
private val trails = mutableListOf<Trail>()
