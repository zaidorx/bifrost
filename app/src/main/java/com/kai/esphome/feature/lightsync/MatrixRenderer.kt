package com.kai.esphome.feature.lightsync

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Composites 32×32 pixel frames from AudioSpectrum band data and metadata.
 *
 * All modes render into a caller-provided [IntArray] of 1024 ARGB pixels
 * (row-major: index = y * 32 + x). Alpha is always 0xFF; the caller's
 * [WledMatrixController.sendFrame] strips it to RGB.
 *
 * Modes:
 *   - [SPECTRUM]: 32 frequency bars + falling peak dots + faint scrolling
 *     spectrogram in bottom rows
 *   - [AMBIENT]:  Slow colour waves driven by overall energy + tempo
 *   - [BEAT_FLASH]: Full-matrix colour flash on beat peaks, with decay
 *   - [SPECTRUM_PLUS]: Spectrum bars overlaid on a beat-pulsing colour wash
 */
object MatrixRenderer {

    // ---- Public API ----

    const val WIDTH = 32
    const val HEIGHT = 32
    const val PIXELS = WIDTH * HEIGHT   // 1024

    /** Stable mode identifiers — matches the HA Select entity options. */
    const val MODE_OFF = "Off"
    const val MODE_SPECTRUM = "Spectrum"
    const val MODE_AMBIENT = "Ambient"
    const val MODE_BEAT_FLASH = "BeatFlash"
    const val MODE_SPECTRUM_PLUS = "Spectrum+"

    val ALL_MODES = listOf(MODE_OFF, MODE_SPECTRUM, MODE_AMBIENT, MODE_BEAT_FLASH, MODE_SPECTRUM_PLUS)

    /**
     * Render one frame into [pixels] based on [mode].
     *
     * @param bands   Per-band magnitudes in [0, 1] from AudioSpectrum.snapshot(),
     *                typically 16-32 elements.
     * @param frame   Monotonic frame counter for animation timing.
     * @param energy  Overall audio energy in [0, 1] (computed externally).
     * @param peak    Sudden-onset flag — true when a beat/kick is detected.
     * @param bright  Brightness multiplier in [0, 1].
     */
    fun render(
        mode: String,
        bands: FloatArray,
        frame: Int,
        energy: Float,
        peak: Boolean,
        bright: Float,
        pixels: IntArray,
    ) {
        // Ensure array is sized correctly
        if (pixels.size != PIXELS) return

        val b = bright.coerceIn(0f, 1f)

        when (mode) {
            MODE_SPECTRUM -> renderSpectrum(bands, frame, b, pixels)
            MODE_AMBIENT -> renderAmbient(bands, frame, energy, b, pixels)
            MODE_BEAT_FLASH -> renderBeatFlash(peak, frame, b, pixels)
            MODE_SPECTRUM_PLUS -> renderSpectrumPlus(bands, frame, energy, peak, b, pixels)
            else -> pixels.fill(0)   // Off or unknown
        }
    }

    // ---- Internal state ----

    private var peakHeights = FloatArray(32)   // falling peak dots per column
    private val spectrogram = IntArray(WIDTH * 8) { 0 } // rolling 8-row history
    private var spectroRow = 0
    private var beatGlow = 0f                    // [0, 1] decaying after peak

    // ---- Colour helpers ----

    /** HSV → ARGB (0xFF000000 | R<<16 | G<<8 | B). */
    private fun hsv(h: Float, s: Float, v: Float, bright: Float = 1f): Int {
        val hue = h - kotlin.math.floor(h)  // [0, 1)
        val sat = s.coerceIn(0f, 1f)
        val val_ = (v * bright).coerceIn(0f, 1f)

        val hi = (hue * 6).toInt()
        val f = hue * 6 - hi
        val p = val_ * (1 - sat)
        val q = val_ * (1 - f * sat)
        val t = val_ * (1 - (1 - f) * sat)

        val (r, g, b) = when (hi % 6) {
            0 -> Triple(val_, t, p)
            1 -> Triple(q, val_, p)
            2 -> Triple(p, val_, t)
            3 -> Triple(p, q, val_)
            4 -> Triple(t, p, val_)
            else -> Triple(val_, p, q)
        }
        return (0xFF shl 24) or
            ((r * 255).toInt() shl 16) or
            ((g * 255).toInt() shl 8) or
            (b * 255).toInt()
    }

    /** Simple ARGB from RGB ints. */
    private fun rgb(r: Int, g: Int, b: Int, bright: Float = 1f): Int {
        val br = bright.coerceIn(0f, 1f)
        return (0xFF shl 24) or
            ((r * br).toInt().coerceIn(0, 255) shl 16) or
            ((g * br).toInt().coerceIn(0, 255) shl 8) or
            (b * br).toInt().coerceIn(0, 255)
    }

    // ---- Mode: Spectrum ----

    /**
     * 32 vertical bars + falling peak dots + rolling spectrogram in bottom 8 rows.
     */
    private fun renderSpectrum(bands: FloatArray, frame: Int, bright: Float, pixels: IntArray) {
        val n = minOf(bands.size, 32)

        // 1. Draw bars from bottom up in the top 24 rows
        pixels.fill(0)
        for (col in 0 until n) {
            val raw = bands[col].coerceIn(0f, 1f)
            val barHeight = (raw * 24).toInt().coerceIn(0, 24)

            // Colour: bass = warm (red → yellow), treble = cool (cyan → blue)
            val hue = 0.0f + (col.toFloat() / n) * 0.6f  // red→yellow→green→cyan
            val sat = 0.9f
            val colVal = 0.4f + raw * 0.6f

            for (row in (24 - barHeight) until 24) {
                val idx = row * 32 + col
                if (idx in pixels.indices) {
                    pixels[idx] = hsv(hue, sat, colVal, bright)
                }
            }

            // 2. Peak dot — falls at 1 row per 3 frames
            if (raw > peakHeights[col]) {
                peakHeights[col] = raw
            } else {
                peakHeights[col] = (peakHeights[col] - 1f / 24f * 0.15f).coerceAtLeast(0f)
            }
            val peakRow = 23 - (peakHeights[col] * 23).toInt().coerceIn(0, 23)
            val pIdx = peakRow * 32 + col
            if (pIdx in pixels.indices) {
                pixels[pIdx] = rgb(255, 255, 255, bright)
            }
        }

        // 3. Spectrogram: scroll the bottom 8 rows (rows 24-31)
        //    Each row holds the spectrum snapshot from N frames ago.
        val avgBands = FloatArray(32) { i ->
            if (i < n) bands[i].coerceIn(0f, 1f) else 0f
        }
        // Map bands to 32-bin grey levels
        for (col in 0 until 32) {
            val v = if (col >= n) 0f else bands[col]
            spectrogram[spectroRow * 32 + col] = (v * 255).toInt().coerceIn(0, 255)
        }
        spectroRow = (spectroRow + 1) % 8

        for (r in 0 until 8) {
            val srcRow = (spectroRow + r) % 8
            for (c in 0 until 32) {
                val grey = spectrogram[srcRow * 32 + c]
                if (grey > 5) {
                    // Colour the spectrogram with a subtle hue
                    val h = 0.55f + (c.toFloat() / 32f) * 0.3f  // cyan→blue→magenta
                    val col = hsv(h, 0.7f, grey / 255f, bright * 0.6f)
                    val idx = (24 + r) * 32 + c
                    if (idx in pixels.indices) pixels[idx] = col
                }
            }
        }
    }

    // ---- Mode: Ambient ----

    /**
     * Slow colour waves that drift across the matrix, pulsing subtly with
     * the overall audio energy.
     */
    private fun renderAmbient(bands: FloatArray, frame: Int, energy: Float, bright: Float, pixels: IntArray) {
        val speed = 0.008f
        val hueBase = (frame * speed) % 1.0f
        val energyPulse = 0.5f + energy * 0.5f

        for (y in 0 until 32) {
            for (x in 0 until 32) {
                // Wave 1: diagonal drift
                val wave1 = sin((x * 0.2 + y * 0.15 + frame * 0.02).toDouble()).toFloat()
                // Wave 2: concentric ripples
                val cx = 15.5f; val cy = 15.5f
                val dist = sqrt(((x - cx) * (x - cx) + (y - cy) * (y - cy)).toDouble()).toFloat()
                val wave2 = sin((dist * 0.25 - frame * 0.015).toDouble()).toFloat()

                val hue = (hueBase + wave1 * 0.12f + wave2 * 0.08f) % 1.0f
                val val_ = (0.3f + wave2 * 0.2f + 0.2f * energyPulse).coerceIn(0f, 1f)
                pixels[y * 32 + x] = hsv(hue, 0.6f, val_, bright)
            }
        }

        // Beat flash — subtle brightness bump on energy spikes
        if (energy > 0.85f && frame % 3 == 0) {
            val flash = (energy - 0.85f) * 3f  // 0..0.45
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = ((p shr 16 and 0xFF) * (1f + flash)).toInt().coerceIn(0, 255)
                val g = ((p shr 8 and 0xFF) * (1f + flash)).toInt().coerceIn(0, 255)
                val b = (p and 0xFF).toInt().coerceIn(0, 255)
                pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    // ---- Mode: BeatFlash ----

    /** Full-matrix colour pulse on beat, then decay to dark. */
    private fun renderBeatFlash(peak: Boolean, frame: Int, bright: Float, pixels: IntArray) {
        // Decay the glow
        if (peak) beatGlow = 1.0f
        beatGlow = (beatGlow * 0.88f).coerceAtLeast(0f)

        if (beatGlow < 0.01f) {
            pixels.fill(0)
            return
        }

        val hue = (frame * 0.005f) % 1.0f
        val col = hsv(hue, 0.8f, beatGlow, bright)
        pixels.fill(col)
    }

    // ---- Mode: Spectrum+ ----

    /**
     * Spectrum bars overlaid on a beat-pulsing colour wash background.
     */
    private fun renderSpectrumPlus(
        bands: FloatArray,
        frame: Int,
        energy: Float,
        peak: Boolean,
        bright: Float,
        pixels: IntArray,
    ) {
        // 1. Draw the background colour wash (like Ambient but dimmer)
        val speed = 0.006f
        val hueBase = (frame * speed) % 1.0f
        val energyPulse = 0.4f + energy * 0.6f

        if (peak) beatGlow = 1.0f
        beatGlow = (beatGlow * 0.85f).coerceAtLeast(0f)

        for (y in 0 until 32) {
            for (x in 0 until 32) {
                val wave = sin((x * 0.2 + y * 0.15 + frame * 0.025).toDouble()).toFloat()
                val hue = (hueBase + wave * 0.15f + beatGlow * 0.1f) % 1.0f
                val val_ = (0.15f + wave * 0.1f + 0.2f * energyPulse).coerceIn(0f, 1f)
                pixels[y * 32 + x] = hsv(hue, 0.5f, val_, bright * 0.5f)
            }
        }

        // 2. Overlay spectrum bars (same as Spectrum, no spectrogram background)
        val n = minOf(bands.size, 32)
        for (col in 0 until n) {
            val raw = bands[col].coerceIn(0f, 1f)
            val barHeight = (raw * 24).toInt().coerceIn(0, 24)
            val hue = 0.0f + (col.toFloat() / n) * 0.6f
            val sat = 0.9f
            val colVal = 0.5f + raw * 0.5f

            for (row in (24 - barHeight) until 24) {
                val idx = row * 32 + col
                if (idx in pixels.indices) {
                    pixels[idx] = hsv(hue, sat, colVal, bright)
                }
            }

            // Peak dot
            if (raw > peakHeights[col]) peakHeights[col] = raw
            else peakHeights[col] = (peakHeights[col] - 1f / 24f * 0.12f).coerceAtLeast(0f)

            val peakRow = 23 - (peakHeights[col] * 23).toInt().coerceIn(0, 23)
            val pIdx = peakRow * 32 + col
            if (pIdx in pixels.indices) {
                pixels[pIdx] = rgb(255, 255, 255, bright)
            }
        }
    }

    // ---- Utility ----

    /** Reset internal state (peak dots, spectrogram history, glow). */
    fun reset() {
        peakHeights.fill(0f)
        spectrogram.fill(0)
        spectroRow = 0
        beatGlow = 0f
    }
}
