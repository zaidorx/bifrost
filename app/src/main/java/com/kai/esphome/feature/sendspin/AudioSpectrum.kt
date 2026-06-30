package com.kai.esphome.feature.sendspin

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Our own audio-reactive spectrum analyzer — the native engine behind the
 * visualizer screen. [AudioRenderer] feeds it the exact PCM it writes to the
 * speaker, and the Compose visualizer pulls smoothed band magnitudes per frame.
 *
 * Pipeline: PCM → mono float ring buffer → Hann window → radix-2 FFT →
 * magnitudes → log-spaced bands → dB normalize → per-band attack/decay smoothing.
 *
 * **Beat sync:** PCM is handed to AudioTrack ~1-2 s *before* it reaches the DAC
 * (the deep-buffer HAL holds ~2 s). If we FFT'd the newest written samples the
 * bars would run that far ahead of the sound. So [AudioRenderer] tells us the
 * current output latency (written-minus-played frames) and we analyze the window
 * that is *actually audible right now*, extrapolated between feeds by wall-clock.
 *
 * The ring is sized well beyond that latency so the audible window is always
 * still present (the earlier 85 ms ring was *smaller than one 96 ms chunk*, which
 * wrapped mid-chunk and produced a periodic, music-independent artifact).
 *
 * Single producer (sendspin render thread, [feed]) + single consumer (UI frame
 * loop, [snapshot]); the ring is lock-guarded, the rest is consumer-local.
 */
object AudioSpectrum {

    /** FFT window size (power of two). ~43 ms at 48 kHz. */
    private const val FFT_SIZE = 2048

    /** ~5.5 s of mono audio — comfortably covers the deep-buffer output latency. */
    private const val RING_SIZE = 1 shl 18  // 262144

    private const val MIN_DB = -68f
    private const val MAX_DB = -6f
    private const val DECAY = 0.86f
    // Only decay after a REAL stop. The deep-buffer HAL drains in coarse bursts,
    // so PCM is fed in clusters with large gaps even during continuous playback;
    // between feeds the audible window keeps advancing through buffered audio (see
    // the extrapolation in snapshot), so we keep analyzing. Too short a timeout
    // mistook those normal gaps for silence and strobed the bars 0→peak→0.
    private const val SILENCE_MS = 3000L

    private val lock = Any()
    private val ring = FloatArray(RING_SIZE)
    private var writePos = 0
    private var sampleRate = 48000
    private var latencyFrames = 0L
    private var lastFeedNanos = 0L
    private var lastFeedMs = 0L

    // Consumer-thread-local scratch (no per-frame allocation).
    private val window = FloatArray(FFT_SIZE)
    private val re = FloatArray(FFT_SIZE)
    private val im = FloatArray(FFT_SIZE)
    private val hann = FloatArray(FFT_SIZE) { 0.5f - 0.5f * cos(2.0 * Math.PI * it / (FFT_SIZE - 1)).toFloat() }
    private var smoothed: FloatArray? = null

    /**
     * Push a chunk of interleaved PCM (the bytes handed to AudioTrack), downmixed
     * to mono into the ring. [latencyFrames] = frames written but not yet played
     * (AudioTrack output backlog), so [snapshot] can align to what's audible.
     * Cheap by design — the FFT runs consumer-side.
     */
    fun feed(pcm: ByteArray, channels: Int, bitDepth: Int, sampleRate: Int, latencyFrames: Long) {
        if (channels <= 0) return
        val bytesPerSample = bitDepth / 8
        if (bytesPerSample <= 0) return
        val frameBytes = bytesPerSample * channels
        val frames = pcm.size / frameBytes
        if (frames == 0) return

        synchronized(lock) {
            this.sampleRate = sampleRate
            this.latencyFrames = latencyFrames.coerceIn(0, (RING_SIZE - FFT_SIZE).toLong())
            this.lastFeedNanos = System.nanoTime()
            this.lastFeedMs = System.currentTimeMillis()
            var pos = writePos
            var off = 0
            for (f in 0 until frames) {
                var acc = 0f
                for (c in 0 until channels) {
                    acc += sampleAt(pcm, off, bitDepth)
                    off += bytesPerSample
                }
                ring[pos] = acc / channels
                pos++
                if (pos == RING_SIZE) pos = 0
            }
            writePos = pos
        }
    }

    /** Decode one little-endian PCM sample at [off] to a float in [-1, 1]. */
    private fun sampleAt(pcm: ByteArray, off: Int, bitDepth: Int): Float = when (bitDepth) {
        16 -> {
            val s = (pcm[off].toInt() and 0xFF) or (pcm[off + 1].toInt() shl 8)
            s / 32768f
        }
        24 -> {
            val s = (pcm[off].toInt() and 0xFF) or
                ((pcm[off + 1].toInt() and 0xFF) shl 8) or
                (pcm[off + 2].toInt() shl 16)
            s / 8388608f
        }
        32 -> {
            val s = (pcm[off].toInt() and 0xFF) or
                ((pcm[off + 1].toInt() and 0xFF) shl 8) or
                ((pcm[off + 2].toInt() and 0xFF) shl 16) or
                (pcm[off + 3].toInt() shl 24)
            s / 2147483648f
        }
        8 -> ((pcm[off].toInt() and 0xFF) - 128) / 128f
        else -> 0f
    }

    /**
     * Current smoothed spectrum as [bandCount] values in [0, 1]. Called once per
     * animation frame. Returns the shared smoothing array — copy it to retain.
     */
    fun snapshot(bandCount: Int): FloatArray {
        var out = smoothed
        if (out == null || out.size != bandCount) {
            out = FloatArray(bandCount)
            smoothed = out
        }

        val sr: Int
        val silent: Boolean
        synchronized(lock) {
            sr = sampleRate
            silent = (System.currentTimeMillis() - lastFeedMs) > SILENCE_MS
            // Align to the audible window: step back from the newest written
            // sample by the output backlog, minus however much has played since
            // the last feed (extrapolated by wall-clock for smoothness).
            val playedSinceFeed = ((System.nanoTime() - lastFeedNanos) * sr / 1_000_000_000L)
            var offset = latencyFrames - playedSinceFeed
            if (offset < 0) offset = 0
            if (offset > RING_SIZE - FFT_SIZE) offset = (RING_SIZE - FFT_SIZE).toLong()
            var idx = writePos - 1 - offset.toInt() - (FFT_SIZE - 1)
            idx %= RING_SIZE
            if (idx < 0) idx += RING_SIZE
            for (i in 0 until FFT_SIZE) {
                window[i] = ring[idx]
                idx++
                if (idx == RING_SIZE) idx = 0
            }
        }

        if (silent) {
            for (b in 0 until bandCount) out[b] *= DECAY
            return out
        }

        for (i in 0 until FFT_SIZE) {
            re[i] = window[i] * hann[i]
            im[i] = 0f
        }
        fft(re, im)

        val binHz = sr.toFloat() / FFT_SIZE
        val logLo = ln(40f)
        val logHi = ln(minOf(16000f, sr / 2f))
        val norm = 2f / FFT_SIZE

        for (b in 0 until bandCount) {
            val f0 = Math.exp((logLo + (logHi - logLo) * b / bandCount).toDouble()).toFloat()
            val f1 = Math.exp((logLo + (logHi - logLo) * (b + 1) / bandCount).toDouble()).toFloat()
            val bin0 = (f0 / binHz).toInt().coerceAtLeast(1)
            var bin1 = (f1 / binHz).toInt().coerceAtLeast(bin0 + 1)
            if (bin1 > FFT_SIZE / 2) bin1 = FFT_SIZE / 2
            var peak = 0f
            for (k in bin0 until bin1) {
                val mag = hypot(re[k].toDouble(), im[k].toDouble()).toFloat() * norm
                if (mag > peak) peak = mag
            }
            val db = 20f * log10(peak + 1e-6f)
            val level = ((db - MIN_DB) / (MAX_DB - MIN_DB)).coerceIn(0f, 1f)
            out[b] = if (level >= out[b]) level else out[b] * DECAY + level * (1f - DECAY)
        }
        return out
    }


    /** In-place iterative radix-2 FFT. Twiddles accumulated in double to limit drift. */
    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * Math.PI / len
            val wr = cos(ang)
            val wi = sin(ang)
            var i = 0
            while (i < n) {
                var curR = 1.0
                var curI = 0.0
                val half = len / 2
                for (k in 0 until half) {
                    val aR = re[i + k]; val aI = im[i + k]
                    val bR = re[i + k + half]; val bI = im[i + k + half]
                    val tR = (curR * bR - curI * bI).toFloat()
                    val tI = (curR * bI + curI * bR).toFloat()
                    re[i + k] = aR + tR; im[i + k] = aI + tI
                    re[i + k + half] = aR - tR; im[i + k + half] = aI - tI
                    val nR = curR * wr - curI * wi
                    curI = curR * wi + curI * wr
                    curR = nR
                }
                i += len
            }
            len = len shl 1
        }
    }

    /**
     * Copy the latest latency-aligned time-domain waveform into [out].
     * [out] may be any size; samples are decimated to fit. Consumer-thread-safe.
     */
    fun waveform(out: FloatArray) {
        val n = out.size
        synchronized(lock) {
            val stride = window.size / n
            for (i in 0 until n) {
                out[i] = window[i * stride]
            }
        }
    }
}
