package com.kai.esphome.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import com.kai.esphome.feature.sendspin.AudioSpectrum
import com.kai.esphome.feature.visualizer.VisualizerSettings
import com.kai.esphome.feature.visualizer.effects.drawAuroraWaves
import com.kai.esphome.feature.visualizer.effects.drawAudioDebug
import com.kai.esphome.feature.visualizer.effects.drawCyberMatrix
import com.kai.esphome.feature.visualizer.effects.drawFlame
import com.kai.esphome.feature.visualizer.effects.drawHoloBlinds
import com.kai.esphome.feature.visualizer.effects.drawMossBall
import com.kai.esphome.feature.visualizer.effects.drawAurumLeaf
import com.kai.esphome.feature.visualizer.effects.drawShambhala
import com.kai.esphome.feature.visualizer.effects.drawCyberCity
import com.kai.esphome.feature.visualizer.effects.drawDataCloud
import com.kai.esphome.feature.visualizer.effects.drawGlowSphere
import com.kai.esphome.feature.visualizer.effects.drawDisneyDroneShow
import com.kai.esphome.feature.visualizer.effects.drawDefqonMainstage
import com.kai.esphome.feature.visualizer.effects.drawFestivalStage
import com.kai.esphome.feature.visualizer.effects.drawHexGlobe
import com.kai.esphome.feature.visualizer.effects.drawTrailsStream
import com.kai.esphome.feature.visualizer.effects.drawAnunakiSphere
import com.kai.esphome.feature.visualizer.effects.drawFractalOrb
import com.kai.esphome.feature.visualizer.effects.drawInsideQuantum
import com.kai.esphome.feature.visualizer.effects.drawMilkDropWarp
import com.kai.esphome.feature.visualizer.effects.drawGhostRainbow
import com.kai.esphome.feature.visualizer.effects.drawNeonHexTunnel
import com.kai.esphome.feature.visualizer.effects.drawFluidSmoke
import com.kai.esphome.feature.visualizer.effects.drawCyberGrid
import com.kai.esphome.feature.visualizer.effects.drawDataDashboard
import com.kai.esphome.feature.visualizer.effects.drawRazor1911
import com.kai.esphome.feature.visualizer.effects.drawThreeDEqualizer
import com.kai.esphome.feature.visualizer.effects.drawMilkDrop
import com.kai.esphome.feature.visualizer.effects.drawFireworksShow
import com.kai.esphome.feature.visualizer.effects.drawCyberGrid
import com.kai.esphome.feature.visualizer.effects.drawDataDashboard
import com.kai.esphome.feature.visualizer.effects.drawRazor1911
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Native audio-reactive visualizer — our own rendering, fed by [AudioSpectrum]
 * (the PCM this node is decoding for the speaker, aligned to what's audible), so
 * it's in beat-sync with the music. No webview, no third-party client.
 *
 * [style] (HA "Visualizer Style" select) chooses the look — see when-branch.
 * Long-press anywhere to exit on-device (the HA switch is the primary control).
 */
@Composable
fun VisualizerScreen(style: String, settings: VisualizerSettings = VisualizerSettings(), onDismiss: () -> Unit) {
    val bandCount = 72
    var bands by remember { mutableStateOf(FloatArray(bandCount)) }
    val peaks = remember { FloatArray(bandCount) }
    // Fluid-interpolated bands & frame counter for neon wave
    val smoothBands = remember { FloatArray(bandCount) }
    val waveForm = remember { FloatArray(256) }
    var neonFrame by remember { mutableStateOf(0) }
    // NeonWave shapes
    val neonShapes = remember { Array(40) { NeonShape.random() } }

    LaunchedEffect(Unit) {
        val waveBuf = FloatArray(256)
        while (true) {
            withFrameNanos { }
            val b = AudioSpectrum.snapshot(bandCount)
            AudioSpectrum.waveform(waveBuf)
            for (i in peaks.indices) peaks[i] = maxOf(b[i], peaks[i] - PEAK_FALL)
            bands = b.copyOf()
            // Fluid interpolation
            for (i in smoothBands.indices) {
                smoothBands[i] = smoothBands[i] * 0.70f + bands[i] * 0.30f
            }
            for (i in waveForm.indices) waveForm[i] = waveBuf[i]
            neonFrame++
        }
    }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures(onLongPress = { onDismiss() }) }
    ) {
        val n = bands.size
        val frm = neonFrame
        when (style.lowercase()) {
            "mirror" -> drawMirror(bands, n)
            "radial" -> drawRadial(bands, n)
            "blocks" -> drawBlocks(bands, n)
            "peak" -> drawPeak(bands, peaks, n)
            "wave" -> drawWave(bands, n)
            "neonwave" -> drawNeonWave(smoothBands, waveForm, n, neonShapes, frm, settings)
            "dots" -> drawDots(bands, n)
            "circular" -> drawCircular(bands, waveForm, n, frm, settings)
            "polysphere" -> drawPolySphere(bands, n, frm, settings)
            "tunnel" -> drawTunnel(bands, waveForm, n, frm, settings)
            "waveterrain" -> drawWaveTerrain(bands, n, frm, settings)
            "vumeter" -> drawVUMeter(bands, n, frm, settings)
            "sheetmusic" -> drawSheetMusic(bands, waveForm, n, frm, settings)
            "ascii" -> drawAscii(bands, n, frm, settings)
            "aurorawaves" -> drawAuroraWaves(bands, n, frm, settings)
            "audiodebug" -> drawAudioDebug(bands, waveForm, n, frm, settings)
            "cybermatrix" -> drawCyberMatrix(bands, n, frm, settings)
            "flame" -> drawFlame(bands, n, frm, settings)
            "holoblinds" -> drawHoloBlinds(bands, n, frm, settings)
            "mossball" -> drawMossBall(bands, n, frm, settings)
            "aurumleaf" -> drawAurumLeaf(bands, n, frm, settings)
            "shambhala" -> drawShambhala(bands, n, frm, settings)
            "cybercity" -> drawCyberCity(bands, n, frm, settings)
            "datacloud" -> drawDataCloud(bands, n, frm, settings)
            "glowsphere" -> drawGlowSphere(bands, n, frm, settings)
            "disneydronesh" -> drawDisneyDroneShow(bands, n, frm, settings)
            "defqonmainstage" -> drawDefqonMainstage(bands, n, frm, settings)
            "festivalstage" -> drawFestivalStage(bands, n, frm, settings)
            "hexglobe" -> drawHexGlobe(bands, n, frm, settings)
            "trailsstream" -> drawTrailsStream(bands, n, frm, settings)
            "anunakisphere" -> drawAnunakiSphere(bands, n, frm, settings)
            "fractalorb" -> drawFractalOrb(bands, n, frm, settings)
            "insidequantum" -> drawInsideQuantum(bands, n, frm, settings)
            "milkdropwarp" -> drawMilkDropWarp(bands, waveForm, n, frm, settings)
            "ghostrainbow" -> drawGhostRainbow(bands, n, frm, settings)
            "neonhextunnel" -> drawNeonHexTunnel(bands, n, frm, settings)
            "fluidsmoke" -> drawFluidSmoke(bands, n, frm, settings)
            "cybergrid" -> drawCyberGrid(bands, n, frm, settings)
            "datadashboard" -> drawDataDashboard(bands, n, frm, settings)
            "razor1911" -> drawRazor1911(bands, n, frm, settings)
            "threeDequalizer" -> drawThreeDEqualizer(bands, n, frm, settings)
            "milkdrop" -> drawMilkDrop(bands, waveForm, n, frm, settings)
            "fireworksshow" -> drawFireworksShow(bands, n, frm, settings)
            // Unimplemented styles fall through to default bars
            "cosmicparticles", "glitchdatabend", "psychedelicskull", "crterminal", "msdefrag" -> drawBars(bands, n)
            else -> drawBars(bands, n)
        }
    }
}

private const val PEAK_FALL = 0.012f

/** A floating shape for the NeonWave background. */
private data class NeonShape(
    val type: Int, // 0=circle, 1=triangle, 2=square, 3=cross
    var x: Float,
    var y: Float,
    var size: Float,
    var rotation: Float,
    val rotSpeed: Float,
    val isFilled: Boolean,
    val pulseFactor: Float,
    val colorIndex: Int,
) {
    companion object {
        private val TYPES = intArrayOf(0, 1, 2, 3)
        private val COLORS = intArrayOf(0xFF00FFFF.toInt(), 0xFFFF00FF.toInt(), 0xFF8A2BE2.toInt(), 0xFF00FFCC.toInt())
        fun random() = NeonShape(
            type = TYPES.random(),
            x = Math.random().toFloat(),
            y = Math.random().toFloat(),
            size = 10f + Math.random().toFloat() * 40f,
            rotation = (Math.random().toFloat() * Math.PI * 2).toFloat(),
            rotSpeed = (Math.random().toFloat() - 0.5f) * 0.02f,
            isFilled = Math.random() > 0.7,
            pulseFactor = Math.random().toFloat(),
            colorIndex = (0..3).random(),
        )
    }
}

/** cyan → magenta → red sweep across the spectrum, brightening with level. */
private fun barColor(i: Int, n: Int, level: Float): Color {
    val hue = (195f + (i.toFloat() / n) * 165f) % 360f
    return Color.hsv(hue, 0.85f, (0.45f + 0.55f * level).coerceIn(0f, 1f))
}

private fun DrawScope.drawBars(bands: FloatArray, n: Int) {
    val slot = size.width / n
    val stroke = (slot * 0.6f).coerceAtLeast(2f)
    val base = size.height * 0.96f
    for (i in 0 until n) {
        val v = bands[i]
        val x = slot * (i + 0.5f)
        drawLine(barColor(i, n, v), Offset(x, base), Offset(x, base - size.height * 0.86f * v), stroke, StrokeCap.Round)
    }
}

private fun DrawScope.drawMirror(bands: FloatArray, n: Int) {
    val slot = size.width / n
    val stroke = (slot * 0.6f).coerceAtLeast(2f)
    val mid = size.height / 2f
    for (i in 0 until n) {
        val v = bands[i]
        val len = mid * 0.92f * v
        val x = slot * (i + 0.5f)
        drawLine(barColor(i, n, v), Offset(x, mid - len), Offset(x, mid + len), stroke, StrokeCap.Round)
    }
}

private fun DrawScope.drawRadial(bands: FloatArray, n: Int) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val inner = min(size.width, size.height) * 0.16f
    val maxLen = min(size.width, size.height) * 0.34f
    val stroke = ((2f * Math.PI.toFloat() * inner) / n * 0.6f).coerceAtLeast(2f)
    for (i in 0 until n) {
        val v = bands[i]
        val ang = (i.toFloat() / n) * 2f * Math.PI.toFloat() - Math.PI.toFloat() / 2f
        val ca = cos(ang); val sa = sin(ang)
        drawLine(
            barColor(i, n, v),
            Offset(cx + ca * inner, cy + sa * inner),
            Offset(cx + ca * (inner + maxLen * v), cy + sa * (inner + maxLen * v)),
            stroke, StrokeCap.Round,
        )
    }
}

/** Segmented LED-meter bars. */
private fun DrawScope.drawBlocks(bands: FloatArray, n: Int) {
    val segments = 22
    val slot = size.width / n
    val barW = slot * 0.62f
    val base = size.height * 0.96f
    val top = size.height * 0.10f
    val segGap = (base - top) / segments * 0.28f
    val segH = (base - top) / segments - segGap
    for (i in 0 until n) {
        val lit = (bands[i] * segments).toInt()
        val x = slot * (i + 0.5f) - barW / 2f
        for (s in 0 until lit) {
            val y = base - (s + 1) * (segH + segGap)
            drawRect(barColor(i, n, (s + 1).toFloat() / segments), Offset(x, y), androidx.compose.ui.geometry.Size(barW, segH))
        }
    }
}

/** Bars with a slowly-falling peak cap. */
private fun DrawScope.drawPeak(bands: FloatArray, peaks: FloatArray, n: Int) {
    val slot = size.width / n
    val stroke = (slot * 0.6f).coerceAtLeast(2f)
    val base = size.height * 0.96f
    val span = size.height * 0.86f
    for (i in 0 until n) {
        val v = bands[i]
        val x = slot * (i + 0.5f)
        drawLine(barColor(i, n, v), Offset(x, base), Offset(x, base - span * v), stroke, StrokeCap.Round)
        val py = base - span * peaks[i]
        drawLine(Color.White.copy(alpha = 0.85f), Offset(x - stroke / 2f, py), Offset(x + stroke / 2f, py), (stroke * 0.4f).coerceAtLeast(2f))
    }
}

/** Filled spectrum ribbon. */
private fun DrawScope.drawWave(bands: FloatArray, n: Int) {
    val base = size.height * 0.94f
    val span = size.height * 0.82f
    val step = size.width / (n - 1)
    val path = Path().apply {
        moveTo(0f, base)
        for (i in 0 until n) lineTo(i * step, base - span * bands[i])
        lineTo(size.width, base)
        close()
    }
    drawPath(
        path,
        Brush.horizontalGradient(listOf(Color(0xFF12B5C9), Color(0xFF3F4FE0), Color(0xFF9B30D9), Color(0xFFD9305A))),
        alpha = 0.55f,
    )
    val line = Path().apply {
        moveTo(0f, base - span * bands[0])
        for (i in 1 until n) lineTo(i * step, base - span * bands[i])
    }
    drawPath(line, Brush.horizontalGradient(listOf(Color(0xFF5CE1FF), Color(0xFFB07BFF), Color(0xFFFF6B9D))), style = Stroke(width = 4f))
}

/**
 * Neon Wave — Voltviz-style: floating geometric shapes, two neon waveform traces,
 * frequency bars with reflections, and colors that cycle.
 */
private fun DrawScope.drawNeonWave(
    bands: FloatArray,
    waveform: FloatArray,
    n: Int,
    shapes: Array<NeonShape>,
    frame: Int,
    settings: VisualizerSettings,
) {
    val w = size.width
    val h = size.height
    val centerY = h / 2f
    val hueShift = (settings.hueShift + frame * 0.4f * settings.speed) % 360f
    val sens = settings.sensitivity
    val sc = settings.scale
    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)

    // 1. Floating background shapes — orbit, rotate, pulse with bass
    for (shape in shapes) {
        shape.x += 0.0005f
        shape.y -= 0.0003f
        if (shape.x > 1.1f) shape.x = -0.1f
        if (shape.y < -0.1f) shape.y = 1.1f
        shape.rotation += shape.rotSpeed
        val sx = shape.x * w
        val sy = shape.y * h
        val pulse = 1f + bass * shape.pulseFactor * 0.5f
        val currentSize = shape.size * pulse
        val colorInt = when (shape.colorIndex) {
            0 -> Color(0xFF00FFFF)
            1 -> Color(0xFFFF00FF)
            2 -> Color(0xFF8A2BE2)
            else -> Color(0xFF00FFCC)
        }
        val alpha = (0.2f + bass * 0.3f).coerceIn(0f, 1f)
        drawCircle(colorInt.copy(alpha = alpha), radius = currentSize, center = Offset(sx, sy))
        if (shape.type == 1) {
            val p = Path().apply {
                moveTo(sx, sy - currentSize)
                lineTo(sx + currentSize * 0.866f, sy + currentSize * 0.5f)
                lineTo(sx - currentSize * 0.866f, sy + currentSize * 0.5f)
                close()
            }
            drawPath(p, colorInt.copy(alpha = alpha))
        }
    }

    // 2. Horizontal center line
    drawLine(Color.Cyan.copy(alpha = 0.15f), Offset(0f, centerY), Offset(w, centerY), strokeWidth = 2f)

    // 3. Primary waveform (Magenta) from time-domain data
    val waveCount = waveform.size
    val sliceWidth = w / waveCount.toFloat()
    val primary = Path().apply {
        for (i in 0 until waveCount) {
            val v = waveform[i]
            val y = centerY + v * (h / 3f) * 0.5f
            if (i == 0) moveTo(0f, y) else lineTo(i * sliceWidth, y)
        }
    }
    val magentaHue = (300f + hueShift) % 360f
    val magenta = Color.hsv(magentaHue, 1f, 0.6f)
    drawPath(primary, magenta.copy(alpha = 0.06f), style = Stroke(width = 36f, cap = StrokeCap.Round))
    drawPath(primary, magenta.copy(alpha = 0.12f), style = Stroke(width = 22f, cap = StrokeCap.Round))
    drawPath(primary, magenta.copy(alpha = 0.25f), style = Stroke(width = 12f, cap = StrokeCap.Round))
    drawPath(primary, magenta.copy(alpha = 0.55f), style = Stroke(width = 5f, cap = StrokeCap.Round))
    drawPath(primary, magenta, style = Stroke(width = 2.5f, cap = StrokeCap.Round))

    // 4. Secondary waveform (Cyan) — offset with sin modulation
    val secondary = Path().apply {
        for (i in 0 until waveCount) {
            val v = waveform[i]
            val off = sin(i * 0.05f)
            val y = centerY + v * (h / 4f) * 0.5f + off * 10f
            if (i == 0) moveTo(0f, y) else lineTo(i * sliceWidth, y)
        }
    }
    val cyanHue = (180f + hueShift) % 360f
    val cyan = Color.hsv(cyanHue, 1f, 0.6f)
    drawPath(secondary, cyan.copy(alpha = 0.08f), style = Stroke(width = 28f, cap = StrokeCap.Round))
    drawPath(secondary, cyan.copy(alpha = 0.20f), style = Stroke(width = 12f, cap = StrokeCap.Round))
    drawPath(secondary, cyan.copy(alpha = 0.50f), style = Stroke(width = 4f, cap = StrokeCap.Round))

    // 5. Bottom frequency bars (from frequency bands)
    val barCount = 72
    val barWidth = (w / barCount) * 0.6f
    val barSpacing = (w / barCount) * 0.4f
    for (i in 0 until barCount) {
        val value = bands[i]
        val barHeight = value * (h / 4f)
        val barX = i * (barWidth + barSpacing) + barSpacing / 2f
        val barY = h - barHeight - 40f
        val hue = (180f + (i.toFloat() / barCount) * 40f + hueShift) % 360f
        val barColor = Color.hsv(hue, 1f, 0.6f)
        drawRect(barColor, Offset(barX, barY), Size(barWidth, barHeight))
        drawRect(barColor.copy(alpha = 0.3f), Offset(barX, h - 40f), Size(barWidth, barHeight * 0.3f))
    }

    // 6. Decorative wavy line at bottom
    val waveLine = Path().apply {
        for (i in 0 until w.toInt() step 10) {
            val wy = h - 15f + sin(i * 0.02f + frame * 0.02f) * 10f
            if (i == 0) moveTo(i.toFloat(), wy) else lineTo(i.toFloat(), wy)
        }
    }
    drawPath(waveLine, cyan.copy(alpha = 0.6f), style = Stroke(width = 2f, cap = StrokeCap.Round))
}

/** Floating dots per band. */
private fun DrawScope.drawDots(bands: FloatArray, n: Int) {
    val slot = size.width / n
    val base = size.height * 0.94f
    val span = size.height * 0.82f
    for (i in 0 until n) {
        val v = bands[i]
        val x = slot * (i + 0.5f)
        drawCircle(barColor(i, n, v), radius = (slot * 0.18f) * (0.4f + v), center = Offset(x, base - span * v))
    }
}

// ─── Circular ────────────────────────────────────────────
/** Radial frequency bars radiating from center with rotating waveform + particles. */
private fun DrawScope.drawCircular(bands: FloatArray, waveForm: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val baseR = minOf(size.width, size.height) * 0.2f
    val bassMag = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val radius = (baseR + bassMag * 0.3f * s.sensitivity) * s.scale
    val bars = 120
    val step = (2f * Math.PI.toFloat()) / bars
    val rot = frame * 0.03f * s.speed

    // Clear with trail effect
    drawRect(Color.Black.copy(alpha = 0.2f), Offset.Zero, size)

    // Radial bars
    for (i in 0 until bars) {
        val bi = (i * n / bars).coerceAtMost(n - 1)
        val v = bands[bi]
        val barH = v * (minOf(size.width, size.height) * 0.3f) * s.sensitivity * s.scale
        val ang = i * step + rot
        val ca = cos(ang); val sa = sin(ang)
        val hue = ((i.toFloat() / bars) * 360f + frame * 0.05f * s.speed + s.hueShift) % 360f

        drawLine(
            Color.hsv(hue, 0.8f, 0.6f).copy(alpha = 0.5f + v * 0.5f * s.sensitivity),
            Offset(cx + ca * radius, cy + sa * radius),
            Offset(cx + ca * (radius + barH), cy + sa * (radius + barH)),
            strokeWidth = 3f * s.scale, cap = StrokeCap.Round,
        )

        // Spawn particles on strong beats
        if (v * s.sensitivity > 0.8f && Math.random() < 0.2) {
            circularParticles.add(CircPart(
                x = cx + ca * (radius + barH),
                y = cy + sa * (radius + barH),
                vx = ca * (2f + Math.random().toFloat() * 5f) * s.scale,
                vy = sa * (2f + Math.random().toFloat() * 5f) * s.scale,
                life = 1f, maxLife = 20 + Math.random().toFloat() * 50,
                hue = hue,
                size = (1f + Math.random().toFloat() * 3f) * s.scale,
            ))
        }
    }

    // Draw & update particles
    val pIter = circularParticles.listIterator()
    while (pIter.hasNext()) {
        val p = pIter.next()
        p.x += p.vx * s.speed; p.y += p.vy * s.speed
        p.life += s.speed
        p.vx *= 0.98f; p.vy *= 0.98f
        val alpha = (1f - (p.life / p.maxLife)).coerceIn(0f, 1f)
        if (alpha <= 0f) { pIter.remove(); continue }
        drawCircle(
            Color.hsv(p.hue, 1f, 0.7f).copy(alpha = alpha),
            radius = p.size,
            center = Offset(p.x, p.y),
        )
    }

    // Center waveform
    val sw = 2f * Math.PI.toFloat() * baseR / n
    val path = Path()
    for (i in waveForm.indices) {
        val wf = waveForm[i] * 0.5f + 0.5f
        val y = cy + (wf - 0.5f) * baseR * 0.8f * s.sensitivity
        val x = cx - baseR * 0.5f + (i.toFloat() / waveForm.size) * baseR
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, Color.White.copy(alpha = 0.5f), style = Stroke(width = sw.coerceAtLeast(2f) * s.scale))
}

// Circular particles
private data class CircPart(
    var x: Float, var y: Float, var vx: Float, var vy: Float,
    var life: Float, val maxLife: Float, val hue: Float, val size: Float,
)
private val circularParticles = mutableListOf<CircPart>()

// ─── PolySphere ──────────────────────────────────────────
/** Rotating subdivided icosahedron wireframe with audio-reactive radius + particle bursts. */
private fun DrawScope.drawPolySphere(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width
    val h = size.height
    val cx = w / 2f
    val cy = h / 2f
    val sens = s.sensitivity
    val sc = s.scale
    val spd = s.speed
    val hueShift = s.hueShift

    val bass = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(8).take(16).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(24).take(32).average().toFloat().coerceIn(0f, 1f)

    val baseRadius = minOf(w, h) * 0.25f * sc
    val radius = baseRadius * (1f + bass * 0.3f * sens)

    val rotX = frame * 0.005f * spd
    val rotY = frame * 0.007f * spd

    fun rotate(x: Float, y: Float, z: Float): Triple<Float, Float, Float> {
        val cosX = cos(rotX); val sinX = sin(rotX)
        val cosY = cos(rotY); val sinY = sin(rotY)
        val y1 = y * cosX - z * sinX
        val z1 = y * sinX + z * cosX
        val x2 = x * cosY + z1 * sinY
        val z2 = -x * sinY + z1 * cosY
        return Triple(x2, y1, z2)
    }

    // Icosahedron geometry — generated once
    val ico = polySphereGeo

    // Emit particles on treble
    if (treble * sens > 0.3f && Math.random() < 0.75) {
        repeat(3) {
            val vi = (Math.random() * ico.first.size).toInt().coerceAtMost(ico.first.size - 1)
            val v = ico.first[vi]
            val speed = 2f + Math.random().toFloat() * 8f * spd * treble
            polySphereParticles.add(PolySpherePart(
                x = v.first * radius, y = v.second * radius, z = v.third * radius,
                vx = v.first * speed, vy = v.second * speed, vz = v.third * speed,
                life = 1f, maxLife = 0.5f + Math.random().toFloat() * 1f,
            ))
        }
    }

    // Draw background
    drawRect(Color(0xFF050508), Offset.Zero, Size(w, h))

    // Draw particles
    val iter = polySphereParticles.listIterator()
    while (iter.hasNext()) {
        val p = iter.next()
        p.x += p.vx; p.y += p.vy; p.z += p.vz
        p.life -= 0.02f * spd
        if (p.life <= 0f) { iter.remove(); continue }

        val (rx, ry, rz) = rotate(p.x, p.y, p.z)
        val pScale = 500f / (500f + rz)
        val px = cx + rx * pScale
        val py = cy + ry * pScale
        val alpha = (p.life / p.maxLife).coerceIn(0f, 1f)
        drawLine(
            Color.Magenta.copy(alpha = alpha * 0.8f),
            Offset(px, py),
            Offset(px - p.vx * pScale * 2f, py - p.vy * pScale * 2f),
            strokeWidth = 2f * pScale * sc,
            cap = StrokeCap.Round,
        )
    }

    // Project and sort faces
    val faces = ico.second
    val props = ico.third
    val projected = faces.mapIndexed { i, face ->
        val prop = props[i]
        val v0 = ico.first[face.a]; val v1 = ico.first[face.b]; val v2 = ico.first[face.c]
        val fx = (v0.first + v1.first + v2.first) / 3f
        val fy = (v0.second + v1.second + v2.second) / 3f
        val fz = (v0.third + v1.third + v2.third) / 3f
        val off = if (prop.detached) prop.off * mid * 50f * sens else 0f

        val p0 = rotate(v0.first * radius + fx * off, v0.second * radius + fy * off, v0.third * radius + fz * off)
        val p1 = rotate(v1.first * radius + fx * off, v1.second * radius + fy * off, v1.third * radius + fz * off)
        val p2 = rotate(v2.first * radius + fx * off, v2.second * radius + fy * off, v2.third * radius + fz * off)
        val cz = (p0.third + p1.third + p2.third) / 3f
        ProjectedFace(p0, p1, p2, cz, prop)
    }.sortedByDescending { it.z }

    for (face in projected) {
        val isFront = face.z < 0f
        val s0 = 500f / (500f + face.p0.third)
        val s1 = 500f / (500f + face.p1.third)
        val s2 = 500f / (500f + face.p2.third)

        val x0 = cx + face.p0.first * s0; val y0 = cy + face.p0.second * s0
        val x1 = cx + face.p1.first * s1; val y1 = cy + face.p1.second * s1
        val x2 = cx + face.p2.first * s2; val y2 = cy + face.p2.second * s2

        val baseHue = if (face.prop.cyan) 180f else 300f
        val hue = (baseHue + hueShift) % 360f
        val alpha = if (isFront) 0.8f else 0.15f

        val path = Path().apply {
            moveTo(x0, y0); lineTo(x1, y1); lineTo(x2, y2); close()
        }

        if (face.prop.filled && isFront) {
            drawPath(path, Color.hsv(hue, 1f, 0.5f).copy(alpha = alpha * 0.3f))
        }

        val lineW = (if (isFront) 1.5f else 0.5f) * sc
        drawPath(path, Color.hsv(hue, 1f, 0.6f).copy(alpha = alpha), style = Stroke(width = lineW, cap = StrokeCap.Round))
    }
}

private data class ProjectedFace(
    val p0: Triple<Float, Float, Float>,
    val p1: Triple<Float, Float, Float>,
    val p2: Triple<Float, Float, Float>,
    val z: Float,
    val prop: PolySphereFaceProp,
)

private data class PolySphereFaceProp(val filled: Boolean, val detached: Boolean, val off: Float, val cyan: Boolean)

private val polySphereParticles = mutableListOf<PolySpherePart>()
private data class PolySpherePart(var x: Float, var y: Float, var z: Float, var vx: Float, var vy: Float, var vz: Float, var life: Float, val maxLife: Float)

private data class IcoFace(val a: Int, val b: Int, val c: Int)
private val polySphereGeo: Triple<List<Triple<Float, Float, Float>>, List<IcoFace>, List<PolySphereFaceProp>> by lazy {
    val phi = (1f + kotlin.math.sqrt(5f)) / 2f
    val raw = listOf(
        Triple(-1f,  phi, 0f), Triple( 1f,  phi, 0f), Triple(-1f, -phi, 0f), Triple( 1f, -phi, 0f),
        Triple( 0f, -1f,  phi), Triple( 0f,  1f,  phi), Triple( 0f, -1f, -phi), Triple( 0f,  1f, -phi),
        Triple( phi,  0f, -1f), Triple( phi,  0f,  1f), Triple(-phi,  0f, -1f), Triple(-phi,  0f,  1f),
    )
    val norm = raw.map { (x, y, z) ->
        val len = kotlin.math.sqrt(x * x + y * y + z * z)
        Triple(x / len, y / len, z / len)
    }
    var curVerts = norm.toMutableList()
    var curFaces = listOf(
        IcoFace(0, 11, 5), IcoFace(0, 5, 1), IcoFace(0, 1, 7), IcoFace(0, 7, 10), IcoFace(0, 10, 11),
        IcoFace(1, 5, 9), IcoFace(5, 11, 4), IcoFace(11, 10, 2), IcoFace(10, 7, 6), IcoFace(7, 1, 8),
        IcoFace(3, 9, 4), IcoFace(3, 4, 2), IcoFace(3, 2, 6), IcoFace(3, 6, 8), IcoFace(3, 8, 9),
        IcoFace(4, 9, 5), IcoFace(2, 4, 11), IcoFace(6, 2, 10), IcoFace(8, 6, 7), IcoFace(9, 8, 1),
    )
    repeat(2) {
        val edge = mutableMapOf<Long, Int>()
        fun mid(a: Int, b: Int): Int {
            val key = if (a < b) a.toLong() shl 32 or b.toLong() else b.toLong() shl 32 or a.toLong()
            return edge.getOrPut(key) {
                val p1 = curVerts[a]; val p2 = curVerts[b]
                val mx = (p1.first + p2.first) / 2f
                val my = (p1.second + p2.second) / 2f
                val mz = (p1.third + p2.third) / 2f
                val len = kotlin.math.sqrt(mx * mx + my * my + mz * mz)
                curVerts.add(Triple(mx / len, my / len, mz / len))
                curVerts.size - 1
            }
        }
        val newFaces = mutableListOf<IcoFace>()
        for (f in curFaces) {
            val a = mid(f.a, f.b); val b = mid(f.b, f.c); val c = mid(f.c, f.a)
            newFaces.add(IcoFace(f.a, a, c))
            newFaces.add(IcoFace(f.b, b, a))
            newFaces.add(IcoFace(f.c, c, b))
            newFaces.add(IcoFace(a, b, c))
        }
        curFaces = newFaces
    }
    val props = curFaces.map {
        PolySphereFaceProp(
            filled = Math.random() > 0.85,
            detached = Math.random() > 0.8,
            off = 1f + Math.random().toFloat() * 2f,
            cyan = Math.random() > 0.5,
        )
    }
    Triple(curVerts.toList(), curFaces, props)
}

// ─── Tunnel ──────────────────────────────────────────────
/** 3D dodecagon tunnel with star particles rushing toward camera, audio-reactive. */
private fun DrawScope.drawTunnel(bands: FloatArray, waveForm: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val cx = w / 2f; val cy = h / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val bass = bands.take(6).average().toFloat().coerceIn(0f, 1f)
    val mid = bands.drop(6).take(20).average().toFloat().coerceIn(0f, 1f)
    val treble = bands.drop(26).take(30).average().toFloat().coerceIn(0f, 1f)

    val speedMult = spd * (1f + bass * 2f)
    val baseRadius = 500f * sc * (1f + bass * 0.4f * sens)
    val maxZ = 3000f; val fov = 400f; val sides = 12; val numRings = 30

    drawRect(Color(0xFF02040A).copy(alpha = 0.4f), Offset.Zero, Size(w, h))

    val camAngle = frame * 0.004f * spd
    val camX = kotlin.math.sin(frame * 0.006f * spd) * 150f * sc * (1f + mid)
    val camY = kotlin.math.cos(frame * 0.0045f * spd) * 150f * sc * (1f + mid)

    fun proj(x: Float, y: Float, z: Float): Pair<Float, Float>? {
        if (z < 10f) return null; val scale = fov / z; return Pair(x * scale + cx, y * scale + cy)
    }

    // Star particles
    val time = frame * 0.005f * spd
    tunnelParticles.forEach { p ->
        val pz = p.z - p.speed * speedMult
        if (pz < 10f) { p.z = maxZ; p.angle = Math.random().toFloat() * 2f * Math.PI.toFloat(); return@forEach }
        p.z = pz
        val px = kotlin.math.cos(p.angle + camAngle) * p.radius * sc - camX
        val py = kotlin.math.sin(p.angle + camAngle) * p.radius * sc - camY
        val pr = proj(px, py, p.z)
        if (pr != null) {
            val intensity = (1f - p.z / maxZ).coerceIn(0f, 1f)
            drawCircle(Color.White.copy(alpha = intensity * (0.3f + treble * 0.7f)), radius = p.size * (fov / p.z) * sc, center = Offset(pr.first, pr.second))
        }
    }

    // Rings
    for (i in 0 until numRings) {
        val ringZ = (i.toFloat() / numRings) * maxZ
        val rz = ringZ - (frame * 20f * speedMult) % maxZ
        if (rz < 10f) continue
        val freqIdx = ((1f - rz / maxZ) * n * 0.5f).toInt().coerceIn(0, n - 1)
        val aVal = bands.getOrElse(freqIdx) { 0f }
        val intensity = aVal * sens
        val ringRadius = baseRadius * (1f + intensity * 0.3f)
        val distFade = (1f - rz / maxZ).coerceIn(0f, 1f)
        val hue = (time * 100f + ringZ * 0.05f + hueShift) % 360f
        val alpha = distFade * (0.2f + intensity * 0.8f)
        val lineW = maxOf(1f, (2f + intensity * 8f) * (fov / rz))
        val pts = mutableListOf<Pair<Float, Float>>()
        val ringTwist = rz * 0.002f * kotlin.math.sin(time)
        for (sk in 0 until sides) {
            val a = (sk.toFloat() / sides) * 2f * Math.PI.toFloat() + camAngle + ringTwist
            val x = kotlin.math.cos(a) * ringRadius - camX
            val y = kotlin.math.sin(a) * ringRadius - camY
            proj(x, y, rz)?.let { pts.add(it) }
        }
        if (pts.size == sides) {
            val p = Path().apply {
                moveTo(pts[0].first, pts[0].second)
                for (sk in 1 until sides) lineTo(pts[sk].first, pts[sk].second)
                close()
            }
            drawPath(p, Color.hsv(hue, 1f, 0.6f).copy(alpha = alpha), style = Stroke(width = lineW, cap = StrokeCap.Round))
        }
    }
}

private data class TunPart(var angle: Float, val radius: Float, var z: Float, val speed: Float, val size: Float)
private val tunnelParticles = mutableListOf<TunPart>().apply {
    val maxZ = 3000f; val bR = 500f
    repeat(150) { add(TunPart(Math.random().toFloat() * 2f * Math.PI.toFloat(), bR * (0.2f + Math.random().toFloat() * 2.5f), Math.random().toFloat() * maxZ, 15f + Math.random().toFloat() * 35f, 1f + Math.random().toFloat() * 2f)) }
}

// ─── WaveTerrain ─────────────────────────────────────────
/** 3D scrolling grid terrain with audio-reactive height. */
private fun DrawScope.drawWaveTerrain(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val cx = w / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val cols = 50; val rows = 30; val cellSize = 40

    // Background + stars
    drawRect(Color(0xFF020205), Offset.Zero, Size(w, h))
    terrainStars.forEach { star ->
        val sa = star.alpha + (Math.random().toFloat() - 0.5f) * 0.1f
        val alpha = sa.coerceIn(0.1f, 1f)
        star.alpha = alpha
        drawCircle(Color.White.copy(alpha = alpha), radius = star.size, center = Offset(star.x * w, star.y * h))
    }

    val zOffset = (frame * 4f * spd) % cellSize
    val fov = 500f * sc
    val cameraY = 250f

    fun project(x: Float, y: Float, z: Float): Pair<Float, Float>? {
        if (z < 1f) return null; val scale = fov / z; return Pair(x * scale + cx, y * scale + h / 2f)
    }

    // Generate terrain heights (scrolling)
    val terrainData = terrainHeights
    if (zOffset.toInt() > terrainData.scrollCounter && terrainData.rows.isNotEmpty()) {
        terrainData.scrollCounter++
        terrainData.rows.removeAt(0)
        val newRow = FloatArray(cols)
        for (x in 0 until cols) {
            val dist = kotlin.math.abs(x - cols / 2f) / (cols / 2f)
            val freqIdx = (dist * n * 0.5f).toInt().coerceIn(0, n - 1)
            val val_ = bands.getOrElse(freqIdx) { 0f }
            val noise = kotlin.math.sin(x * 0.5f + frame * 0.002f * spd * 30f) * 30f
            newRow[x] = val_ * 500f * sens + noise
        }
        // Smooth
        for (iter in 0 until 2) {
            val smoothed = FloatArray(cols)
            for (x in 0 until cols) {
                val prev = if (x > 0) newRow[x - 1] else newRow[x]
                val next = if (x < cols - 1) newRow[x + 1] else newRow[x]
                smoothed[x] = (prev + newRow[x] * 2f + next) / 4f
            }
            smoothed.copyInto(newRow)
        }
        terrainData.rows.add(newRow)
    }
    val heights = terrainData.rows

    // Horizon glow
    val horizonY = h / 2f + cameraY * (fov / (rows * cellSize))
    val alpha = (0.3f * sens).coerceIn(0f, 0.5f)
    drawRect(Color.hsv((300f + hueShift) % 360f, 1f, 0.6f).copy(alpha = alpha), Offset(0f, horizonY - 100f), Size(w, 100f))

    // Draw grid back-to-front
    for (y in heights.size - 2 downTo 0) {
        for (x in 0 until cols - 1) {
            val worldX1 = (x - cols / 2f) * cellSize
            val worldX2 = ((x + 1) - cols / 2f) * cellSize
            val worldZ = y * cellSize - zOffset + 100f
            val worldZ2 = (y + 1) * cellSize - zOffset + 100f
            val worldY1 = cameraY - heights[y][x]
            val worldY2 = cameraY - heights[y][x + 1]
            val worldY3 = cameraY - heights.getOrElse(y + 1) { heights[y] }[x]
            val worldY4 = cameraY - heights.getOrElse(y + 1) { heights[y] }.getOrElse(x + 1) { heights[y][x] }

            val p00 = project(worldX1, worldY1, worldZ)
            val p10 = project(worldX2, worldY2, worldZ)
            val p01 = project(worldX1, worldY3, worldZ2)
            val p11 = project(worldX2, worldY4, worldZ2)

            if (p00 != null && p10 != null && p01 != null && p11 != null) {
                val dist = kotlin.math.abs((x + 0.5f) - cols / 2f) / (cols / 2f)
                val baseHue = 300f - dist * 120f
                val hue = (baseHue + hueShift) % 360f
                val zDist = y.toFloat() / heights.size
                val fade = (1f - zDist * zDist).coerceIn(0f, 1f)
                val strokeCol = Color.hsv(hue, 1f, 0.6f).copy(alpha = fade)

                val tri1 = Path().apply { moveTo(p00.first, p00.second); lineTo(p10.first, p10.second); lineTo(p01.first, p01.second); close() }
                val tri2 = Path().apply { moveTo(p10.first, p10.second); lineTo(p11.first, p11.second); lineTo(p01.first, p01.second); close() }
                drawPath(tri1, strokeCol, style = Stroke(width = 1.2f * sc))
                drawPath(tri2, strokeCol, style = Stroke(width = 1.2f * sc))
            }
        }
    }
}

private data class TerrainStar(val x: Float, val y: Float, val size: Float, var alpha: Float)
private val terrainStars = mutableListOf<TerrainStar>().apply { repeat(80) { add(TerrainStar(Math.random().toFloat(), Math.random().toFloat() * 0.6f, 0.5f + Math.random().toFloat() * 1.5f, Math.random().toFloat())) } }

private data class TerrainData(var scrollCounter: Int, val rows: MutableList<FloatArray>)
private val terrainHeights = TerrainData(scrollCounter = 0, rows = mutableListOf<FloatArray>().apply { repeat(30) { add(FloatArray(50)) } })

// ─── VUMeter ─────────────────────────────────────────────
/** Analog VU meter pair. */
private fun DrawScope.drawVUMeter(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val hueShift = s.hueShift; val sc = s.scale; val spd = s.speed
    val level = bands.take(8).average().toFloat().coerceIn(0f, 1f)
    val pad = minOf(w, h) * 0.04f; val gap = minOf(w, h) * 0.025f; val aspect = 1.25f

    var mW = (w - pad * 2f - gap) / 2f; var mH = mW / aspect
    if (mH > h - pad * 2f) { mH = h - pad * 2f; mW = mH * aspect }
    mW *= minOf(sc, 2f); mH *= minOf(sc, 2f)

    val totalW = mW * 2f + gap
    val sx = (w - totalW) / 2f; val sy = (h - mH) / 2f

    drawMeterFace(sx, sy, mW, mH, level, hueShift, "L")
    drawMeterFace(sx + mW + gap, sy, mW, mH, level * 0.95f, hueShift, "R")
}

private fun DrawScope.drawMeterFace(x: Float, y: Float, w: Float, h: Float, level: Float, hueShift: Float, label: String) {
    val cx = x + w / 2f; val pivotY = y + h * 0.85f; val R = h * 0.62f

    // Housing + face (plain rects, no round rects)
    drawRect(Color(0xFF0D0D0D), Offset(x - 3f, y - 3f), Size(w + 6f, h + 6f))
    drawRect(Color(0xFFD4C49A), Offset(x, y), Size(w, h))

    // VU label via simple colored band
    drawRect(Color(0xFF2A2A2A), Offset(cx - 20f, y + h * 0.06f), Size(40f, 4f))

    // Arc scale (bottom half circle)
    val sweep = 180f; val start = 180f
    drawArc(Color(0xFF2A2A2A), start, sweep, useCenter = false, topLeft = Offset(cx - R, pivotY - R), size = Size(R * 2f, R * 2f), style = Stroke(width = 2f))
    drawArc(Color.hsv((0f + hueShift) % 360f, 0.8f, 0.42f), start, level * sweep, useCenter = false, topLeft = Offset(cx - R, pivotY - R), size = Size(R * 2f, R * 2f), style = Stroke(width = 3f, cap = StrokeCap.Round))

    // Needle
    val needleAngle = start + (180f - level * sweep.coerceIn(0f, 180f))
    val needleRad = Math.toRadians(needleAngle.toDouble()).toFloat()
    val tipX = cx + kotlin.math.sin(needleRad) * R * 1.02f
    val tipY = pivotY - kotlin.math.cos(needleRad) * R * 1.02f
    val cwX = cx - kotlin.math.sin(needleRad) * R * 0.12f
    val cwY = pivotY + kotlin.math.cos(needleRad) * R * 0.12f
    drawPath(Path().apply { moveTo(cwX, cwY); lineTo(tipX, tipY) }, Color.hsv((0f + hueShift) % 360f, 0.6f, 0.28f), style = Stroke(width = maxOf(1.2f, w * 0.005f), cap = StrokeCap.Round))
    // & pivot dot
    drawCircle(Color(0xFF222222), radius = w * 0.022f, center = Offset(cx, pivotY))
}

// ─── SheetMusic ──────────────────────────────────────────
/** 3D musical staff with notes rushing toward camera. */
private fun DrawScope.drawSheetMusic(bands: FloatArray, waveForm: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height; val cx = w / 2f
    val sens = s.sensitivity; val sc = s.scale; val spd = s.speed; val hueShift = s.hueShift
    val horizonY = h * 0.08f; val groundY = (h * 0.95f - horizonY) / sc.coerceAtLeast(0.1f)
    val laneSpread = (w * 0.48f) / sc.coerceAtLeast(0.1f)
    val staffOffsets = listOf(-1f, -0.75f, -0.5f, -0.25f, -0.05f, 0.05f, 0.25f, 0.5f, 0.75f, 1f)
    val maxZ = 2600f; val baseSpeed = 12f

    fun project(x: Float, y: Float, z: Float): Pair<Float, Float>? {
        val fov = 600f; if (z < -fov + 10f) return null
        val scale = fov / (fov + z); return Pair(x * scale + cx, y * scale + horizonY)
    }

    // Background gradient
    drawRect(Color(0xFF050505), Offset.Zero, Size(w, h))

    // Spawn notes
    val bassAvg = bands.take(4).average().toFloat()
    val midAvg = bands.drop(4).take(12).average().toFloat()
    val trebleAvg = bands.drop(16).take(20).average().toFloat()
    val bandGates = listOf(138f, 124f, 112f)

    if (frame % 4 == 0) {
        for (lineIdx in 0 until 10) {
            val band: Int = when { lineIdx <= 3 || lineIdx in 5..7 -> 0 else -> 2 }
            val gate = bandGates[band.coerceIn(0, 2)] - when (band) { 0 -> bassAvg; 1 -> midAvg; else -> trebleAvg } * 38f
            val value = bands.getOrElse((lineIdx * n / 10).coerceIn(0, n - 1)) { 0f }
            val bandBoost = if (band == 0) 1.3f else if (band == 2) 1.25f else 1.05f
            if (value * sens * bandBoost > gate / 255f + Math.random().toFloat() * 0.16f) {
                val baseHue = if (band == 0) 18f else if (band == 2) 218f else 142f
                val noteZ = maxZ.toFloat()
                val staff = if (lineIdx < 5) 0 else 1
                noteList.add(MusicNote(staff = staff, line = lineIdx % 5, z = noteZ, baseHue = baseHue, arcTo = -1))
            }
        }
    }

    // Draw staves
    val staffX = staffOffsets.map { it * laneSpread }
    val leftStaff = staffX.take(5)
    val rightStaff = staffX.drop(5)
    val allStaffs = listOf(leftStaff, rightStaff)
    for (staffLines in allStaffs) {
        for (sx in staffLines) {
            val p = Path()
            for (stepZ in 0..maxZ.toInt() step 100) {
                val p2 = project(sx * sc, groundY * sc, stepZ.toFloat())
                if (p2 != null) { if (stepZ == 0) p.moveTo(p2.first, p2.second) else p.lineTo(p2.first, p2.second) }
            }
            drawPath(p, Color.White.copy(alpha = 0.15f), style = Stroke(width = 2f * sc))
        }
    }

    // Draw notes
    val iter = noteList.listIterator()
    while (iter.hasNext()) {
        val note = iter.next()
        note.z -= baseSpeed * spd
        if (note.z < -200f) { iter.remove(); continue }
        val staffLines = if (note.staff == 0) leftStaff else rightStaff
        val x = staffLines.getOrElse(note.line) { staffLines.first() }
        val p = project(x * sc, groundY * sc, note.z)
        if (p != null) {
            val radiusX = 24f * (600f / (600f + note.z)) * sc
            val radiusY = 10f * (600f / (600f + note.z)) * sc
            val color = Color.hsv((note.baseHue + hueShift) % 360f, 1f, 0.65f)
            drawOval(color, topLeft = Offset(p.first - radiusX, p.second - radiusY), size = Size(radiusX * 2f, radiusY * 2f))
        }
    }
}

private data class MusicNote(val staff: Int, val line: Int, var z: Float, val baseHue: Float, val arcTo: Int)
private val noteList = mutableListOf<MusicNote>()

// ─── Ascii ───────────────────────────────────────────────
/** Frequency bars rendered as ASCII characters, history-scrolling. */
private fun DrawScope.drawAscii(bands: FloatArray, n: Int, frame: Int, s: VisualizerSettings) {
    val w = size.width; val h = size.height
    val charW = maxOf(8f, w / 80f)
    val cellSize = (charW * 1.6f).toInt()
    val lineH = (cellSize * 1.1f).toInt()
    val cols = (w / charW).toInt()
    val rows = (h / lineH).toInt()

    // Build new column from frequency data
    val col = FloatArray(cols) { i ->
        val idx = (i.toFloat() / cols * n).toInt().coerceIn(0, n - 1)
        (bands[idx] * s.sensitivity).coerceIn(0f, 1f)
    }
    asciiHistory.add(0, col)
    val maxRows = (rows * s.scale).toInt().coerceIn(1, rows)
    while (asciiHistory.size > maxRows) asciiHistory.removeAt(asciiHistory.lastIndex)

    // Clear
    drawRect(Color.Black, Offset.Zero, Size(w, h))

    val time = frame * 0.001f * s.speed
    val cellH = lineH.toFloat()
    for (rowIdx in asciiHistory.indices) {
        val rowData = asciiHistory[rowIdx]
        val fade = (1f - rowIdx.toFloat() / asciiHistory.size * 0.6f).coerceIn(0f, 1f)
        for (x in 0 until minOf(cols, rowData.size)) {
            val v = rowData[x]
            if (v < 0.02f) continue
            val hue = ((x.toFloat() / cols) * 120f + s.hueShift + time * 30f) % 360f
            val barH = v * cellH * 0.8f
            drawRect(
                Color.hsv(hue, 0.85f, (0.4f + v * 0.4f)).copy(alpha = (0.3f + v * 0.7f) * fade),
                Offset(x * charW, rowIdx * cellH + cellH - barH),
                Size(charW * 0.7f, barH),
            )
        }
    }
}

private val asciiHistory = mutableListOf<FloatArray>()
