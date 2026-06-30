package com.kai.esphome.feature.voice

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Server-side VAD pipeline. Used on 32-bit ARM devices where the
 * local-Silero path is blocked by [[reference_onnxruntime_armeabiv7a_sigbus]].
 *
 * Opens a long-lived chunked POST to `vad-stream /stream` and pipes
 * int16 PCM @ 16k mono continuously. The server does VAD + pyannote +
 * STT + voice-hub forwarding; replies route back via Muninn → TTS →
 * media_player just like the local path.
 *
 * The connection auto-restarts on drop. ~32 KB/s upstream per device.
 */
class StreamingAmbientPipeline(
    private val scope: CoroutineScope,
    val config: Config,
) {
    data class Config(
        val deviceId: String,
        val streamUrl: String = "",  // e.g. http://voice-hub.local:10402/stream
        val reconnectDelayMs: Long = 1500L,
    )

    private val tag = "AmbientStream"
    private val running = AtomicBoolean(false)

    // Audio queue feeding the OkHttp request body. Bounded so a stalled
    // connection can't grow unbounded — oldest dropped on full. 200 ×
    // ~6.4 KB ≈ 1.2 MB / ~10 s buffer.
    private val pcmQueue = ArrayBlockingQueue<ByteArray>(200)
    @Volatile private var lastDropLogMs = 0L
    private val sentinelEOF = ByteArray(0)

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)  // server keeps open
        .writeTimeout(0, TimeUnit.MILLISECONDS) // open-ended upload
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build()

    // Separate short-timeout client for the tiny /wake POST — the streaming
    // `http` above has no timeouts, so a fire-and-forget on it could strand a
    // coroutine if vad-stream is unreachable.
    private val wakeHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    // POST /wake derived from the /stream URL (same host:port).
    private val wakeUrl: String = config.streamUrl.removeSuffix("/stream") + "/wake"

    private val supervisorJob: Job
    private var currentCall: okhttp3.Call? = null

    /** Tracks the room the active stream was opened with, so we can detect
     *  drift against [[RoomState]] and force a reconnect with the new header. */
    @Volatile private var streamRoom: String = ""

    init {
        running.set(true)
        supervisorJob = scope.launch(Dispatchers.IO) { runWithReconnect() }
        // Reconnect-on-room-change: X-Room is sent once per stream, so when
        // HA pushes a new area (e.g. first-boot resolution) we have to drop
        // the open stream and let runWithReconnect() re-open with the new
        // value. No-op if it matches whatever the stream was opened with.
        scope.launch(Dispatchers.Default) {
            RoomState.flow.collect { value ->
                if (running.get() && value != streamRoom && currentCall != null) {
                    Log.i(tag, "room changed '$streamRoom' → '$value' — reconnecting stream")
                    try { currentCall?.cancel() } catch (_: Throwable) {}
                }
            }
        }
        Log.i(tag, "started device_id=${config.deviceId} stream_url=${config.streamUrl}")
    }

    /**
     * Wake-word one-shot, parity with [AmbientPipeline.triggerWake].
     *
     * VAD/STT/forwarding all happen on vad-stream (.40:10402), so we can't tag
     * the forward locally. Instead we POST /wake to arm a per-device window on
     * the server; the next segment vad-stream dispatches gets `wake_word` set,
     * which voice-hub force-engages on (bypassing the "is this for Kai?" gate)
     * → command routes to Muninn, exactly like the 64-bit [AmbientPipeline].
     * Fire-and-forget on a short-timeout client; failures just fall back to the
     * normal engagement gate.
     */
    fun triggerWake(phrase: String) {
        if (!running.get()) return
        scope.launch(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url(wakeUrl)
                    .header("X-Device-Id", config.deviceId)
                    .header("X-Wake-Word", phrase)
                    .post(ByteArray(0).toRequestBody(null))
                    .build()
                wakeHttp.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        Log.i(tag, "wake '$phrase' armed on server ($wakeUrl)")
                    } else {
                        Log.w(tag, "wake POST HTTP ${resp.code}")
                    }
                }
            } catch (t: Throwable) {
                Log.w(tag, "wake POST failed: ${t.message}")
            }
        }
    }

    /** Same shape as [AmbientPipeline.submit] — drop-in tee from the mic loop. */
    fun submit(bytes: ByteArray, length: Int) {
        if (!running.get()) return
        val copy = bytes.copyOf(length)
        if (!pcmQueue.offer(copy)) {
            val now = System.currentTimeMillis()
            if (now - lastDropLogMs > 60_000) {
                Log.w(tag, "PCM queue full — dropping chunks (network slow?)")
                lastDropLogMs = now
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        // Unblock writeBody's take() with sentinel so the request body
        // completes cleanly instead of stranding the HTTP thread.
        pcmQueue.clear()
        pcmQueue.offer(sentinelEOF)
        supervisorJob.cancel()
    }

    // ---------- internal ----------

    private suspend fun runWithReconnect() {
        while (running.get()) {
            try {
                openStream()
            } catch (t: Throwable) {
                if (running.get()) {
                    Log.w(tag, "stream error: ${t.message}; reconnecting")
                }
            }
            if (running.get()) {
                kotlinx.coroutines.delay(config.reconnectDelayMs)
            }
        }
    }

    private fun openStream() {
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            // -1 = chunked transfer; required so OkHttp doesn't buffer
            // the whole upload waiting for a Content-Length.
            override fun contentLength() = -1L
            override fun writeTo(sink: BufferedSink) {
                while (running.get()) {
                    val chunk = pcmQueue.take()
                    if (chunk === sentinelEOF || chunk.isEmpty()) break
                    sink.write(chunk)
                    sink.flush()  // push immediately so server VAD stays current
                }
            }
        }

        val room = RoomState.value
        streamRoom = room
        val reqB = Request.Builder()
            .url(config.streamUrl)
            .header("X-Device-Id", config.deviceId)
        if (room.isNotEmpty()) reqB.header("X-Room", room)
        val req = reqB.post(body).build()

        val call = http.newCall(req)
        currentCall = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("stream HTTP ${resp.code}")
                }
                // Body is the ack — read+discard, then loop will reconnect.
                resp.body?.string()
            }
        } finally {
            currentCall = null
        }
    }
}
