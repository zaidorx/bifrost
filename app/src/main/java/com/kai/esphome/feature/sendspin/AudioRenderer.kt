package com.kai.esphome.feature.sendspin

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Synchronized audio renderer. Decodes and splices incoming audio chunks
 * on the producer (WebSocket) thread, pushes ready-to-write PCM bytes
 * onto a FIFO queue, and drains the queue into AudioTrack on a render
 * thread. Splice keeps the queue aligned to server-clock timestamps:
 * overlap-trim, gap-fill-with-silence, aligned-append — applied to every
 * chunk so MA's reconnect prefill bursts don't overflow the pipeline.
 */
class AudioRenderer(
    private val timeFilter: TimeFilter,
) {
    private val tag = "AudioRenderer"

    private var audioTrack: AudioTrack? = null
    private var decoder: MediaCodec? = null
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    // PCM bytes in playback order. Producer-side splice has already
    // trimmed overlaps and padded gaps so the consumer just writes.
    private val pcmQueue = ConcurrentLinkedQueue<ByteArray>()
    private var renderThread: Thread? = null

    // Current stream config
    private var codec = ""
    private var sampleRate = 44100
    private var channels = 2
    private var bitDepth = 16
    private var codecHeader: ByteArray? = null
    private var bytesPerFrame = 4

    // Stream alignment state
    private var firstChunk = true
    private var nextExpectedTsUs: Long? = null
    private var syncWaitLogged = false

    // Coalesced splice-drop counter. MA's reconnect prefill bursts fire
    // ~20 entirely-overlapping chunks in a row; summarize at INFO on the
    // next accepted chunk rather than logging each one.
    private var spliceDropCount = 0
    private var spliceDropTotalMs = 0L

    // Volume (applied via AudioTrack.setVolume)
    private var volume = 1.0f
    private var muted = false
    private var ducked = false

    var staticDelayMs: Int = 0
        set(value) { field = value.coerceIn(0, 5000) }

    // Advertised to MA in client/hello. MA uses this as the ceiling for
    // how much audio it can pre-roll to us. 384 KB matches LVA and gives
    // ~2 s of PCM pre-roll at 44.1 kHz/16 bit stereo, enough slack to
    // absorb MA event-loop hitches without audible gaps.
    val bufferCapacity: Int get() = 384 * 1024

    // Reported to MA in client/state (player object). Mandatory for players as
    // of the Sendspin RC. MA computes per-player send-ahead as
    // max(required_lead_time_ms, min_buffer_ms) + static_delay_ms, and for a
    // group uses the max across members — so these only ever *increase* how far
    // ahead MA pre-rolls; they never shift the absolute play timestamp (sync is
    // governed by the clock filter + static_delay). Conservative on Android:
    // the player must have MediaCodec decode warmed up and the deep-buffer
    // (POWER_SAVING) AudioTrack primed before the first chunk's timestamp, which
    // is more startup work than LVA's ALSA path (default 250 ms). Under-declaring
    // risks start-of-stream truncation — the exact failure the deep-buffer path
    // and 2 s pre-roll were chosen to avoid. These are static initial estimates;
    // the spec allows updating them via a later client/state once warmup is
    // empirically measured (post-warmup refinement is a possible follow-up).
    val requiredLeadTimeMs: Int get() = 400
    // Ongoing jitter-buffer floor during playback. Wi-Fi tablets see more jitter
    // than the wired desk, so keep a 500 ms floor to absorb network/decode
    // variance without inflating startup latency.
    val minBufferMs: Int get() = 500

    val isStreaming: Boolean get() = running.get()

    // --- Volume fade (smooth duck/unduck) ---
    // The hardware gain currently applied to the AudioTrack. Ramped toward
    // the target by `fadeExec` so duck/unduck glide instead of stepping.
    private var appliedGain = 1.0f
    private val fadeExec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "sendspin-fade").apply { isDaemon = true }
    }
    private var fadeFuture: ScheduledFuture<*>? = null

    companion object {
        // Music attenuation under a voice announcement. 0.15 ≈ -16.5 dB —
        // deeper than the old 0.2 so the spoken line sits clearly above the
        // music (paired with the announce player running at full volume).
        private const val DUCK_GAIN = 0.15f
        // Glide time for duck/unduck. Long enough to be smooth, short enough
        // that the announcement isn't talking over still-loud music.
        private const val FADE_MS = 250L
        private const val FADE_STEP_MS = 20L
        // Cap the decoded-PCM queue at ~10 s to accommodate MA's worst-case
        // pre-roll: the advertised bufferCapacity (384 KB) is measured in
        // encoded-FLAC bytes; FLAC decodes at ~2-3× into PCM, so 384 KB of
        // FLAC can be up to ~8 s of PCM on harder-to-compress tracks.
        // Mirrors LVA's 10 s ring buffer. 104 ms/chunk × 96 = 10 s.
        private const val QUEUE_TARGET_CHUNKS = 96
    }

    /**
     * Called on stream/start. Cold path (first stream or format change)
     * tears down + restarts the pipeline; warm path (same format, already
     * streaming) preserves the queue and decoder so the splice logic can
     * align the next chunk against what's already queued.
     */
    fun configureStream(
        codec: String,
        sampleRate: Int,
        channels: Int,
        bitDepth: Int,
        codecHeader: ByteArray?,
    ) {
        val formatChanged = this.codec != codec || this.sampleRate != sampleRate ||
                this.channels != channels || this.bitDepth != bitDepth

        if (formatChanged || audioTrack == null) {
            stop()
            this.codec = codec
            this.sampleRate = sampleRate
            this.channels = channels
            this.bitDepth = bitDepth
            this.codecHeader = codecHeader
            this.bytesPerFrame = channels * (bitDepth / 8)
            firstChunk = true
            nextExpectedTsUs = null
            syncWaitLogged = false
            pcmQueue.clear()
            flushSpliceDropBurst()
            start()
            Log.i(tag, "Stream configured (cold start): $codec ${sampleRate}Hz ${channels}ch ${bitDepth}bit")
        } else {
            // Per spec: stream_start during an active stream with the same
            // format is a reconfigure, not a reset. Don't flush the queue,
            // don't restart AudioTrack, don't reset the decoder. The next
            // incoming chunk's server timestamp splices against
            // nextExpectedTsUs so playback continues seamlessly across
            // MA's reconnect-triggered extra stream_start events.
            this.codecHeader = codecHeader
            Log.i(tag, "Stream configured (warm restart, splicing): $codec")
        }
    }

    private fun start() {
        if (running.get()) return
        framesWritten = 0L

        val encoding = when (bitDepth) {
            16 -> AudioFormat.ENCODING_PCM_16BIT
            24 -> AudioFormat.ENCODING_PCM_24BIT_PACKED
            32 -> AudioFormat.ENCODING_PCM_32BIT
            else -> AudioFormat.ENCODING_PCM_16BIT
        }
        val channelConfig = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelConfig, encoding)
        val bufSize = maxOf(minBuf * 4, bufferCapacity)

        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelConfig)
                    .setEncoding(encoding)
                    .build()
            )
            .setBufferSizeInBytes(bufSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
        // Route to the deep-buffer HAL path instead of the low-latency
        // one. audio_hw logs showed Android picking "low-latency-playback"
        // which allocates a ~20-50 ms hardware-side buffer regardless of
        // our app-side bufSize — so any MA hiccup >50 ms caused audible
        // hardware underruns. POWER_SAVING forces the generously-buffered
        // music-streaming path that actually uses our 2 s of buffer.
        // API 26+ only; on older devices we fall back to the system default.
        //
        // Exception: Android TV / Google TV — POWER_SAVING routes to the
        // internal "Speaker" HAL path, NOT HDMI, so audio won't reach the
        // AVR/receiver. On TV we skip the override and let the system pick
        // the correct output (which on this platform is generally the
        // low-latency or deep-buffer HDMI path as appropriate).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isTvDevice()) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)
        }
        audioTrack = builder.build()

        applyVolume(immediate = true)
        if (codec != "pcm") setupDecoder()

        running.set(true)
        audioTrack?.play()
        renderThread = thread(name = "sendspin-render", isDaemon = true) { renderLoop() }
        Log.i(tag, "AudioRenderer started: $codec ${sampleRate}Hz ${channels}ch ${bitDepth}bit (buf=${bufSize}B)")
    }

    private fun setupDecoder() {
        val mime = when (codec) {
            "flac" -> MediaFormat.MIMETYPE_AUDIO_FLAC
            "opus" -> MediaFormat.MIMETYPE_AUDIO_OPUS
            else -> return
        }
        try {
            val format = MediaFormat.createAudioFormat(mime, sampleRate, channels)
            when (codec) {
                "flac" -> {
                    val header = codecHeader
                    if (header != null) {
                        val hex = header.take(48).joinToString(" ") { "%02x".format(it) }
                        Log.d(tag, "FLAC CSD-0 from server: ${header.size} bytes, first48=[$hex]")
                        format.setByteBuffer("csd-0", ByteBuffer.wrap(header))
                    } else {
                        Log.w(tag, "FLAC without codec_header — synthesizing streaminfo (likely to fail)")
                        format.setByteBuffer("csd-0", ByteBuffer.wrap(buildFlacStreamInfo(sampleRate, channels, bitDepth)))
                    }
                }
                "opus" -> {
                    codecHeader?.let { format.setByteBuffer("csd-0", ByteBuffer.wrap(it)) }
                    val csd1 = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply { putLong(0); flip() }
                    format.setByteBuffer("csd-1", csd1)
                    val csd2 = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply { putLong(3_840_000); flip() }
                    format.setByteBuffer("csd-2", csd2)
                }
            }
            decoder = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }
            Log.i(tag, "Decoder started: $mime")
        } catch (e: Exception) {
            Log.e(tag, "Failed to create decoder for $codec: ${e.message}")
            decoder = null
        }
    }

    /**
     * Called from SendspinProtocol on a binary audio frame. Runs on the
     * WebSocket reader thread — decode + splice both happen here so the
     * render thread has nothing to do but drain PCM into AudioTrack.
     */
    fun enqueue(serverTsUs: Long, encoded: ByteArray) {
        if (!running.get()) return
        val pcm = decodeToPcm(encoded)
        if (pcm.isEmpty()) return
        val frames = pcm.size / bytesPerFrame
        if (frames <= 0) return

        if (firstChunk) {
            if (!timeFilter.isSynchronized) {
                // Drop until Kalman lands. Costs ~2 s of stream-start
                // latency, prevents multi-second placement swings.
                if (!syncWaitLogged) {
                    Log.i(tag, "Waiting for clock sync before first-chunk alignment (samples=${timeFilter.sampleCount}, err=${timeFilter.stdErrUs.toInt()}us)")
                    syncWaitLogged = true
                }
                return
            }
            alignFirstChunk(serverTsUs, pcm, frames)
            return
        }
        val spliced = spliceByServerTime(serverTsUs, pcm, frames) ?: return
        // Cap queue size by dropping oldest. See QUEUE_TARGET_CHUNKS
        // rationale in companion. Drop-oldest skips audio forward instead
        // of backward, so MA sees us stay near its wall-clock position.
        while (pcmQueue.size >= QUEUE_TARGET_CHUNKS) {
            pcmQueue.poll() ?: break
            queueCapDropCount++
        }
        pcmQueue.offer(spliced)
        if (queueCapDropCount > 0 && queueCapDropCount % 40 == 0L) {
            Log.i(tag, "Queue-cap drops: $queueCapDropCount oldest chunks skipped to keep latency tight")
        }
        // Advance expected timestamp by the *incoming* chunk's duration,
        // not the trimmed output — keeps the anchor in server-clock space
        // regardless of how much we actually enqueued.
        nextExpectedTsUs = serverTsUs + (frames.toLong() * 1_000_000L / sampleRate)
    }

    private var queueCapDropCount = 0L

    private fun alignFirstChunk(serverTsUs: Long, pcm: ByteArray, frames: Int) {
        val targetClientUs = timeFilter.serverToClientTime(serverTsUs) - (staticDelayMs * 1000L)
        val nowUs = timeFilter.clientTimeUs()
        val audioLatencyUs = estimateAudioLatencyUs()
        val leadUs = targetClientUs - audioLatencyUs - nowUs

        if (leadUs > 0) {
            val silenceFrames = (leadUs * sampleRate / 1_000_000L).toInt()
            if (silenceFrames > 0) pcmQueue.offer(makeSilence(silenceFrames))
            pcmQueue.offer(pcm)
            Log.i(tag, "First chunk aligned: lead=${leadUs / 1000}ms, prepended $silenceFrames silence frames")
        } else {
            val dropFrames = (-leadUs * sampleRate / 1_000_000L).toInt()
            if (dropFrames >= frames) {
                Log.w(tag, "First chunk ${-leadUs / 1000}ms late — dropping, retry on next")
                return  // leave firstChunk = true so next chunk re-aligns
            }
            val dropBytes = dropFrames * bytesPerFrame
            pcmQueue.offer(pcm.copyOfRange(dropBytes, pcm.size))
            Log.i(tag, "First chunk ${-leadUs / 1000}ms late, dropped $dropFrames leading frames")
        }
        firstChunk = false
        syncWaitLogged = false
        nextExpectedTsUs = serverTsUs + (frames.toLong() * 1_000_000L / sampleRate)
    }

    /**
     * Align a chunk against the tail of the queue using server-clock
     * timestamps. Returns the bytes to actually enqueue (possibly trimmed)
     * or null if the chunk is entirely redundant. Also writes silence to
     * the queue in the gap case.
     */
    private var spliceLogCount = 0L
    private var spliceOverlapDropCount = 0L
    private var spliceOverlapDropTotalMs = 0L
    private var spliceSilenceFillCount = 0L
    private var spliceSilenceFillTotalMs = 0L

    /**
     * Splice by server-clock timestamp.
     *
     * MA periodically fires bursts of 25 ms chunks whose serverTs is in
     * the past (300–500 ms behind `nextExpectedTsUs`). Offsets within a
     * burst step up by exactly 25 ms per chunk — the signature of audio
     * already played being resent. Those are real duplicates and get
     * dropped. nextExpectedTsUs is intentionally not advanced on drops,
     * so the next fresh chunk (once MA resumes real-time) arrives at a
     * POSITIVE offset equal to the burst duration. Fill that with silence
     * rather than letting the queue starve — silence is smoother than
     * AudioTrack underruns, and the queue cap (drop-oldest) trims the
     * silence back down once fresh chunks resume.
     *
     * Rules:
     *   offsetUs < -1 ms → overlap. Trim leading frames if partial,
     *                      drop entirely if |offset| ≥ chunk duration.
     *   offsetUs > +10 ms → positive gap. Prepend silence of that
     *                       duration to the queue, then append chunk.
     *   otherwise        → aligned, append as-is.
     */
    private fun spliceByServerTime(serverTsUs: Long, pcm: ByteArray, frames: Int): ByteArray? {
        val expected = nextExpectedTsUs ?: return pcm
        val offsetUs = serverTsUs - expected

        spliceLogCount++
        if (spliceLogCount <= 100 || spliceLogCount % 400 == 0L) {
            Log.d(tag, "Splice#$spliceLogCount: offset=${offsetUs / 1000}ms frames=$frames queueSize=${pcmQueue.size}")
        }

        if (offsetUs < -1_000L) {
            val dropFrames = (-offsetUs * sampleRate / 1_000_000L).toInt()
            // Drop the whole chunk when the remainder after trim would be
            // too small to be useful. Otherwise MA's overlap/reconnect
            // bursts leave tiny slivers (e.g. 15 frames ≈ 0.3 ms) whose
            // samples duplicate the tail of the prior chunk — playing that
            // sliver produces an audible "frame-overlap" artifact.
            val minKeepFrames = sampleRate / 100  // 10 ms
            if (dropFrames >= frames - minKeepFrames) {
                spliceOverlapDropCount++
                spliceOverlapDropTotalMs += -offsetUs / 1000L
                if (spliceOverlapDropCount % 40 == 0L) {
                    Log.i(tag, "Overlap drops: $spliceOverlapDropCount chunks, ~${spliceOverlapDropTotalMs} ms total")
                }
                return null
            }
            val dropBytes = dropFrames * bytesPerFrame
            return pcm.copyOfRange(dropBytes, pcm.size)
        }

        if (offsetUs > 1_500_000L) {
            // AudioTrack holds ~2 s of PCM in MODE_STREAM; its internal
            // buffer absorbs any positive offset up to that depth without
            // audible effect. We only insert silence when the gap exceeds
            // the AudioTrack headroom — otherwise every small MA delivery
            // hitch would trigger an audible silence where none was needed.
            // pcmQueue.isEmpty() is not a reliable proxy for starvation
            // because the consumer drains the queue straight into AudioTrack
            // at wire speed, so queue sits at 0 in steady state.
            val cappedOffsetUs = minOf(offsetUs, 500_000L)
            val silenceFrames = (cappedOffsetUs * sampleRate / 1_000_000L).toInt()
            pcmQueue.offer(makeSilence(silenceFrames))
            spliceSilenceFillCount++
            spliceSilenceFillTotalMs += cappedOffsetUs / 1000L
            if (spliceSilenceFillCount % 20 == 0L) {
                Log.i(tag, "Silence fills: $spliceSilenceFillCount chunks, ~${spliceSilenceFillTotalMs} ms total (gap>1.5s, cap=500ms)")
            }
        }

        return pcm
    }

    private fun recordSpliceDropBurst(overlapUs: Long) {
        spliceDropCount++
        spliceDropTotalMs += overlapUs / 1000
    }

    private fun flushSpliceDropBurst() {
        if (spliceDropCount > 0) {
            Log.i(tag, "Splice: dropped $spliceDropCount redundant chunk(s) totalling ${spliceDropTotalMs}ms overlap")
            spliceDropCount = 0
            spliceDropTotalMs = 0L
        }
    }

    private fun makeSilence(frames: Int): ByteArray = ByteArray(frames * bytesPerFrame)

    private fun estimateAudioLatencyUs(): Long {
        val track = audioTrack ?: return 50_000L
        val ts = android.media.AudioTimestamp()
        if (track.getTimestamp(ts) && framesWritten > 0) {
            val nowNs = System.nanoTime()
            val framesPlayedNow = ts.framePosition +
                    (nowNs - ts.nanoTime) * sampleRate / 1_000_000_000L
            val pipelineFrames = framesWritten - framesPlayedNow
            if (pipelineFrames > 0) {
                val latencyUs = pipelineFrames * 1_000_000L / sampleRate
                Log.d(tag, "Latency est: $latencyUs us (pipelineFrames=$pipelineFrames, written=$framesWritten, played=$framesPlayedNow)")
                return latencyUs
            } else {
                Log.d(tag, "Latency est: getTimestamp gave pipelineFrames<=0 ($pipelineFrames), using fallback")
            }
        } else {
            Log.d(tag, "Latency est: getTimestamp unavailable (framesWritten=$framesWritten), trying getLatency")
        }
        // AudioTrack.getLatency() is a hidden but ABI-stable API since
        // Android 3 that returns the total round-trip latency (HAL FIFO +
        // mixer + output circuit). MediaPlayer/ExoPlayer use it internally.
        // More accurate than a hardcoded fallback, especially on first-chunk
        // alignment when getTimestamp has no frames to work with.
        try {
            val method = android.media.AudioTrack::class.java.getMethod("getLatency")
            val latencyMs = method.invoke(track) as? Int ?: -1
            if (latencyMs in 1..2000) {
                val latencyUs = latencyMs * 1000L
                Log.d(tag, "Latency est (getLatency): ${latencyMs}ms")
                return latencyUs
            }
        } catch (e: Exception) {
            Log.d(tag, "getLatency unavailable: ${e.message}")
        }
        // Final fallback: 300 ms matches observed Pixel 6a deep-buffer
        // latency (HAL FIFO ~70 ms + mixer ~50-100 ms + AudioTrack pre-fill
        // threshold). Old 150 ms caused Android to play ~150 ms behind LVA
        // in groups because we under-compensated for real pipeline depth.
        return 300_000L
    }

    // Tracks total frames written to AudioTrack for latency computation.
    @Volatile
    private var framesWritten: Long = 0L

    /** Clear pending audio and reset alignment. Called on stream/clear. */
    fun clearBuffers() {
        pcmQueue.clear()
        firstChunk = true
        nextExpectedTsUs = null
        syncWaitLogged = false
        flushSpliceDropBurst()
        try {
            // pause() is required before flush() for MODE_STREAM AudioTrack —
            // calling flush() on a PLAYING track doesn't reliably discard the
            // HAL-side buffer (~1-2 s of deep-buffered audio still plays out).
            // pause → flush → play gives us an empty pipeline and a track
            // ready to accept new writes.
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.play()
        } catch (_: Exception) {}
        try { decoder?.flush() } catch (_: Exception) {}
        framesWritten = 0L
        Log.d(tag, "Buffers cleared (AudioTrack flushed)")
    }

    // Decoder telemetry — surfaces input-buffer starvation and output-size
    // mismatches that otherwise silently corrupt nextExpectedTsUs tracking.
    private var decodeInputDropCount = 0L
    private var decodeOutputMismatchCount = 0L
    private var decodeLastLogFrames = 0L

    /**
     * Decode encoded → PCM bytes. PCM codec is passthrough. FLAC/Opus go
     * through MediaCodec.
     *
     * Three-phase drain to prevent input/output races:
     *   1. Drain any pending output first (frees input-buffer slots back).
     *   2. Queue this input, retrying if all input buffers are busy.
     *   3. Wait for output with a real timeout, then drain remainder.
     *
     * The old `dequeueInputBuffer(10_000)` + `dequeueOutputBuffer(info, 0)`
     * pattern had two silent failure modes: input was dropped when all
     * buffers were busy (no log, no ts update → next chunk looks like a
     * positive-offset gap), and MediaCodec often hadn't produced output
     * synchronously by the time we polled, so one call returned empty and
     * the next returned 2× PCM — corrupting `nextExpectedTsUs` and causing
     * the next splice to drop the real next chunk as "overlap".
     */
    private fun decodeToPcm(encoded: ByteArray): ByteArray {
        val dec = decoder ?: return encoded
        return try {
            val out = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()

            // Phase 1: drain anything already sitting in the output queue
            // from the previous call. This is the critical piece — if a
            // chunk's output landed after we stopped polling last time,
            // picking it up here keeps output-per-input aligned to 1:1.
            drainAvailableOutput(dec, info, out)

            // Phase 2: queue input. Retry up to 3 × 5 ms if all input slots
            // are busy (decoder working on prior chunk) — keeps the call
            // bounded (≤15 ms) but avoids silent drops.
            var inIdx = dec.dequeueInputBuffer(5_000)
            var retries = 0
            while (inIdx < 0 && retries < 3) {
                drainAvailableOutput(dec, info, out)
                inIdx = dec.dequeueInputBuffer(5_000)
                retries++
            }
            if (inIdx < 0) {
                decodeInputDropCount++
                if (decodeInputDropCount % 20 == 0L) {
                    Log.w(tag, "Decoder input drops: $decodeInputDropCount chunks — decoder backpressured")
                }
                return out.toByteArray()
            }
            val inBuf = dec.getInputBuffer(inIdx)
            if (inBuf != null) {
                inBuf.clear()
                inBuf.put(encoded)
                dec.queueInputBuffer(inIdx, 0, encoded.size, 0, 0)
            }

            // Phase 3: drain output with a timeout on the first iteration
            // to give the decoder a chance to produce output for THIS input
            // before we return. INFO_OUTPUT_FORMAT_CHANGED (-2) on the first
            // decoded frame is normal — it means the real output is on the
            // NEXT dequeue, so we loop instead of bailing out.
            var drainIterations = 0
            var gotAnyOutput = false
            while (drainIterations < 8) {
                val timeoutUs = if (!gotAnyOutput) 15_000L else 0L
                val outIdx = dec.dequeueOutputBuffer(info, timeoutUs)
                when {
                    outIdx >= 0 -> {
                        readOutputBuffer(dec, outIdx, info, out)
                        gotAnyOutput = true
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        Log.i(tag, "Decoder output format available: ${dec.outputFormat}")
                        // Loop to pick up the real buffer on next dequeue.
                    }
                    else -> break  // INFO_TRY_AGAIN_LATER / BUFFERS_CHANGED
                }
                drainIterations++
            }

            val result = out.toByteArray()
            val resultFrames = if (bytesPerFrame > 0) result.size.toLong() / bytesPerFrame else 0L
            decodeLastLogFrames += resultFrames
            // Expected frames per chunk: FLAC blocksize is 4608 for 48 kHz,
            // but is codec-dependent — log if output is zero or >2× typical.
            if (resultFrames == 0L || resultFrames > 10_000L) {
                decodeOutputMismatchCount++
                if (decodeOutputMismatchCount % 20 == 0L) {
                    Log.w(tag, "Decoder output anomalies: $decodeOutputMismatchCount (latest $resultFrames frames)")
                }
            }
            result
        } catch (e: IllegalStateException) {
            // MediaCodec went to Released/Error state — usually triggered by
            // a WS disconnect+reconnect racing with an in-flight dequeue.
            // Recreate the decoder so the next chunk plays; this call's
            // chunk is lost but further chunks recover cleanly.
            Log.w(tag, "Decoder in bad state (${e.message}) — rebuilding")
            try { dec.release() } catch (_: Exception) {}
            decoder = null
            setupDecoder()
            ByteArray(0)
        } catch (e: Exception) {
            Log.e(tag, "Decode error: ${e.message}")
            ByteArray(0)
        }
    }

    private fun drainAvailableOutput(
        dec: MediaCodec,
        info: MediaCodec.BufferInfo,
        out: ByteArrayOutputStream,
    ) {
        while (true) {
            val outIdx = dec.dequeueOutputBuffer(info, 0)
            if (outIdx < 0) break
            readOutputBuffer(dec, outIdx, info, out)
        }
    }

    private fun readOutputBuffer(
        dec: MediaCodec,
        outIdx: Int,
        info: MediaCodec.BufferInfo,
        out: ByteArrayOutputStream,
    ) {
        val outBuf = dec.getOutputBuffer(outIdx)
        if (outBuf != null && info.size > 0) {
            outBuf.position(info.offset)
            outBuf.limit(info.offset + info.size)
            val bytes = ByteArray(info.size)
            outBuf.get(bytes)
            out.write(bytes)
        }
        dec.releaseOutputBuffer(outIdx, false)
    }

    private fun buildFlacStreamInfo(sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val buf = ByteBuffer.allocate(42).order(ByteOrder.BIG_ENDIAN)
        buf.put(0x66); buf.put(0x4c); buf.put(0x41); buf.put(0x43)
        buf.put(0x80.toByte()); buf.put(0x00); buf.put(0x00); buf.put(0x22)
        buf.putShort(4096); buf.putShort(4096)
        buf.put(0); buf.put(0); buf.put(0); buf.put(0); buf.put(0); buf.put(0)
        val srChanBps = (sampleRate.toLong() shl 12) or
                ((channels - 1).toLong() shl 9) or
                ((bitsPerSample - 1).toLong() shl 4)
        buf.putInt((srChanBps shr 8).toInt())
        buf.putInt((srChanBps shl 24).toInt())
        repeat(16) { buf.put(0) }
        return buf.array()
    }

    private fun renderLoop() {
        val track = audioTrack ?: return
        var writeCount = 0L
        while (running.get()) {
            if (paused.get()) {
                try { Thread.sleep(10) } catch (_: InterruptedException) { break }
                continue
            }
            val chunk = pcmQueue.poll()
            if (chunk == null) {
                try { Thread.sleep(2) } catch (_: InterruptedException) { break }
                continue
            }
            if (chunk.isNotEmpty()) {
                track.write(chunk, 0, chunk.size)
                framesWritten += chunk.size / bytesPerFrame
                // Feed the exact PCM going to the speaker to our spectrum
                // analyzer. Pass the current output backlog (written-minus-played
                // frames) so the visualizer can align to what's audible NOW — the
                // deep-buffer HAL plays ~1-2 s behind our writes. Both counters
                // reset together on flush, so the difference is well-defined.
                val played = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                val latencyFrames = (framesWritten - played).coerceAtLeast(0L)
                AudioSpectrum.feed(chunk, channels, bitDepth, sampleRate, latencyFrames)
                if (writeCount++ % 500 == 0L) {
                    Log.d(tag, "AudioTrack write #$writeCount: ${chunk.size}B, queueSize=${pcmQueue.size}")
                }
            }
        }
    }

    /** Pause rendering without stopping the stream. */
    fun pause() {
        paused.set(true)
        audioTrack?.pause()
        Log.d(tag, "Paused")
    }

    /** Resume rendering after pause. */
    fun resume() {
        paused.set(false)
        audioTrack?.play()
        Log.d(tag, "Resumed")
    }

    fun setVolume(vol: Float) {
        volume = vol.coerceIn(0f, 1f)
        applyVolume()
    }

    fun setMuted(m: Boolean) {
        muted = m
        applyVolume()
    }

    /**
     * Attenuate output for voice-announcement overlay. Keeps the stream
     * flowing so MA sees a live client (pausing AudioTrack makes MA treat
     * us as stalled and enter a reconnect-prefill loop). Ducks/unducks with
     * a short fade (FADE_MS) so the transition glides instead of stepping.
     */
    fun setDucked(d: Boolean) {
        ducked = d
        applyVolume()
    }

    /** Target hardware gain for the current volume/mute/duck state. */
    private fun targetGain(): Float {
        val base = if (muted) 0f else volume
        return if (ducked) base * DUCK_GAIN else base
    }

    private fun applyVolume(immediate: Boolean = false) {
        val target = targetGain()
        if (immediate) {
            cancelFade()
            setHwGain(target)
        } else {
            rampTo(target)
        }
    }

    /** Glide the applied gain to [target] over FADE_MS in small steps. */
    @Synchronized
    private fun rampTo(target: Float) {
        cancelFade()
        val from = appliedGain
        if (abs(target - from) < 0.001f) { setHwGain(target); return }
        val startNs = System.nanoTime()
        val durNs = FADE_MS * 1_000_000.0
        fadeFuture = fadeExec.scheduleAtFixedRate({
            val t = ((System.nanoTime() - startNs) / durNs).coerceIn(0.0, 1.0).toFloat()
            setHwGain(from + (target - from) * t)
            if (t >= 1f) cancelFade()
        }, 0, FADE_STEP_MS, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun cancelFade() {
        fadeFuture?.cancel(false)
        fadeFuture = null
    }

    private fun setHwGain(g: Float) {
        appliedGain = g
        try { audioTrack?.setVolume(g) } catch (_: Exception) {}
    }

    fun stop() {
        running.set(false)
        renderThread?.interrupt()
        renderThread = null
        pcmQueue.clear()
        firstChunk = true
        nextExpectedTsUs = null
        syncWaitLogged = false
        flushSpliceDropBurst()
        try { decoder?.stop(); decoder?.release() } catch (_: Exception) {}
        decoder = null
        try { audioTrack?.stop(); audioTrack?.release() } catch (_: Exception) {}
        audioTrack = null
        Log.i(tag, "AudioRenderer stopped")
    }

    /**
     * Detect Android TV / Google TV via the hidden SystemProperties API.
     *
     * On TV platforms POWER_SAVING routes to the internal speaker HAL path,
     * not HDMI, so audio never reaches the AVR/receiver. We skip the deep-
     * buffer override on these devices and let Android's audio policy pick
     * the correct HDMI path.
     */
    private fun isTvDevice(): Boolean {
        try {
            val clazz = Class.forName("android.os.SystemProperties")
            val method = clazz.getMethod("get", String::class.java)
            val value = method.invoke(null, "ro.build.characteristics") as? String ?: ""
            return "tv" in value
        } catch (_: Exception) {
            return false
        }
    }
}
