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
 * DefqonMainstage — festival mainstage light show.
 * Stage silhouette, laser beams, crowd dots jumping, spark particles on kick.
 */
fun DrawScope.drawDefqonMainstage(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(6).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(6).take(20).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(26).take(20).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    val time = frame * 0.02f * spd

    // ─── Stage silhouette ───
    val stageBot = h - 40f * sc
    val stageH = 80f * sc
    val stageW = w * 0.4f
    // Main stage trapezoid
    val stagePath = Path().apply {
        moveTo(cx - stageW, stageBot)
        lineTo(cx - stageW * 0.6f, stageBot - stageH)
        lineTo(cx + stageW * 0.6f, stageBot - stageH)
        lineTo(cx + stageW, stageBot)
        close()
    }
    val stageAlpha = (0.3f + mid * 0.4f).coerceIn(0.1f, 0.8f)
    drawPath(stagePath, Color.hsv(280f + hueShift, 0.5f, 0.2f).copy(alpha = stageAlpha))
    drawPath(stagePath, Color.hsv(280f + hueShift, 0.8f, 0.5f).copy(alpha = stageAlpha * 0.5f), style = Stroke(width = 2f * sc))

    // Center pillar
    val pillarW = 20f * sc
    drawRect(Color.hsv(260f + hueShift, 0.7f, 0.3f).copy(alpha = stageAlpha),
        Offset(cx - pillarW / 2f, stageBot - stageH - 30f * sc), Size(pillarW, 30f * sc))

    // ─── Lasers ───
    val laserCount = 12
    for (i in 0 until laserCount) {
        val angle = -Math.PI.toFloat() / 2f + (i.toFloat() / laserCount - 0.5f) * 1.2f
        val len = (80f + mid * 120f * sens) * sc
        val hue = (260f + i * 30f + hueShift) % 360f
        val alpha = (0.05f + mid * 0.3f * sens).coerceIn(0f, 0.4f)
        val pulse = sin(time * 2f + i * 0.7f) * 0.5f + 0.5f

        drawLine(
            Color.hsv(hue, 1f, 0.8f).copy(alpha = alpha * pulse),
            Offset(cx, stageBot - stageH - 10f * sc),
            Offset(cx + cos(angle) * len, stageBot - stageH - 10f * sc + sin(angle) * len),
            strokeWidth = (1f + pulse * 2f) * sc,
        )
    }

    // ─── Crowd dots (jumping on bass) ───
    if (crowdDots.isEmpty()) {
        val count = 120
        for (i in 0 until count) {
            crowdDots.add(CrowdDot(
                x = (Math.random().toFloat() * w * 0.8f + w * 0.1f),
                baseY = stageBot + 5f + Math.random().toFloat() * 15f,
                phase = Math.random().toFloat() * 2f * Math.PI.toFloat(),
            ))
        }
    }

    for (dot in crowdDots) {
        val jump = bass * 15f * sens * sin(time * 4f + dot.phase)
        val jy = dot.baseY - jump.coerceAtLeast(0f)
        drawCircle(
            Color.hsv(60f + hueShift, 0.3f, 0.5f).copy(alpha = 0.5f + bass * 0.3f),
            radius = 2f * sc,
            center = Offset(dot.x, jy),
        )
    }

    // ─── Spark particles on heavy bass ───
    if (bass > 0.5f && Math.random() < 0.3f) {
        repeat(3) {
            val a = Math.random().toFloat() * 2f * Math.PI.toFloat()
            val speed = 2f + Math.random().toFloat() * 5f
            stageSparks.add(StageSpark(
                cx + (Math.random().toFloat() - 0.5f) * 30f,
                stageBot - stageH,
                cos(a) * speed, sin(a) * speed,
                (hueShift + Math.random().toFloat() * 60f) % 360f,
                0f, 30f + Math.random().toFloat() * 40f,
            ))
        }
    }

    val sparkIter = stageSparks.listIterator()
    while (sparkIter.hasNext()) {
        val s = sparkIter.next()
        s.x += s.vx; s.y += s.vy
        s.vy += 0.05f
        s.life++
        if (s.life >= s.maxLife) { sparkIter.remove(); continue }
        val alpha = (1f - s.life / s.maxLife).coerceIn(0f, 1f)
        drawCircle(Color.hsv(s.hue, 0.9f, 0.7f).copy(alpha = alpha), radius = 1.5f * sc, center = Offset(s.x, s.y))
    }
}

private class CrowdDot(val x: Float, val baseY: Float, val phase: Float)
private class StageSpark(var x: Float, var y: Float, var vx: Float, var vy: Float, val hue: Float, var life: Float, val maxLife: Float)
private val crowdDots = mutableListOf<CrowdDot>()
private val stageSparks = mutableListOf<StageSpark>()
