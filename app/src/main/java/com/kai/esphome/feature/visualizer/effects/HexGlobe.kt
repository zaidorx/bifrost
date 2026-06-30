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
 * HexGlobe — rotating globe with latitude/longitude grid overlay.
 * Blue ocean, green land patches, wireframe grid pulsing with music.
 */
fun DrawScope.drawHexGlobe(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)

    drawRect(Color(0xFF050510), Offset.Zero, Size(w, h))

    val baseR = minOf(w, h) * 0.3f * sc
    val radius = baseR * (1f + bass * 0.08f * sens)
    val time = frame * 0.015f * spd
    val rot = time * 0.3f

    // Ocean circle
    val oceanColor = Color.hsv(210f + hueShift * 0.3f, 0.7f, 0.3f + bass * 0.2f)
    drawCircle(oceanColor, radius = radius, center = Offset(cx, cy))
    drawCircle(oceanColor.copy(alpha = 0.3f), radius = radius * 1.05f, center = Offset(cx, cy))

    // Land patches (random blobs that stay fixed relative to globe rotation)
    if (globeLands.isEmpty()) {
        for (i in 0 until 8) {
            val lat = Math.random().toFloat() * Math.PI.toFloat() - Math.PI.toFloat() / 2f
            val lon = Math.random().toFloat() * 2f * Math.PI.toFloat()
            globeLands.add(GlobeLand(lat, lon, 0.2f + Math.random().toFloat() * 0.3f))
        }
    }

    for (land in globeLands) {
        // Project 3D position on globe to 2D
        val lonRot = land.lon + rot
        val x = sin(lonRot) * cos(land.lat) * radius
        val y = sin(land.lat) * radius
        val z = cos(lonRot) * cos(land.lat) * radius

        // Only draw if facing front (z > 0)
        if (z > 0f) {
            val px = cx + x
            val py = cy + y
            val landSize = land.size * radius * (0.5f + bass * 0.3f)
            val alpha = (0.3f + mid * 0.3f).coerceIn(0.1f, 0.6f)
            drawCircle(
                Color.hsv(120f + hueShift * 0.2f, 0.6f, 0.4f).copy(alpha = alpha),
                radius = landSize,
                center = Offset(px, py),
            )
        }
    }

    // Latitude lines
    val latLines = 6
    for (lat in 0 until latLines) {
        val theta = -Math.PI.toFloat() / 2f + ((lat + 1).toFloat() / (latLines + 1)) * Math.PI.toFloat()
        val r = cos(theta) * radius
        val yOff = sin(theta) * radius
        if (r < 2f) continue
        val path = Path()
        val pts = 20
        for (i in 0..pts) {
            val phi = (i.toFloat() / pts) * 2f * Math.PI.toFloat() + rot
            val px = cx + r * cos(phi)
            val py = cy + yOff + r * sin(phi) * 0.3f // slight perspective
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, Color.hsv(180f + hueShift, 0.5f, 0.6f).copy(alpha = 0.3f), style = Stroke(width = 1f * sc))
    }

    // Longitude lines
    val lonLines = 8
    for (lon in 0 until lonLines) {
        val phi = (lon.toFloat() / lonLines) * 2f * Math.PI.toFloat() + rot
        val path = Path()
        val pts = 20
        for (i in 0..pts) {
            val theta = -Math.PI.toFloat() / 2f + (i.toFloat() / pts) * Math.PI.toFloat()
            val r = cos(theta) * radius
            val yOff = sin(theta) * radius
            val px = cx + r * cos(phi)
            val py = cy + yOff
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, Color.hsv(180f + hueShift, 0.5f, 0.6f).copy(alpha = 0.2f), style = Stroke(width = 0.8f * sc))
    }

    // Highlight arc (pulsing with mids)
    val hlArc = Path()
    val hlPts = 15
    for (i in 0..hlPts) {
        val phi = (i.toFloat() / hlPts) * Math.PI.toFloat() - Math.PI.toFloat() / 2f + rot
        val r = radius * (0.9f + mid * 0.1f * sens)
        val px = cx + r * cos(phi)
        val py = cy + r * sin(phi) * 0.2f
        if (i == 0) hlArc.moveTo(px, py) else hlArc.lineTo(px, py)
    }
    drawPath(hlArc, Color.Cyan.copy(alpha = 0.2f + mid * 0.3f), style = Stroke(width = 3f * sc))
}

private class GlobeLand(val lat: Float, val lon: Float, val size: Float)
private val globeLands = mutableListOf<GlobeLand>()
