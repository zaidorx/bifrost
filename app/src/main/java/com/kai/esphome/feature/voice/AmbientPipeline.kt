package com.kai.esphome.feature.voice

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wake-word-free ambient pipeline. Port of
 * `linux_voice_assistant/ambient.py` for Android.
 *
 * Tap the existing int16 PCM @ 16k mic stream via [submit]; on each
 * Silero VAD speech-end, identify (pyannote) + transcribe (speaches) +
 * forward to voice-hub `/ambient_speech`. Replies route back through
 * the device's existing media_player entity (Muninn → TTS).
 *
 * Self-bleed: drops segments whose speaker_id == [selfSpeakerId]
 * locally — never forwards to the gate.
 */
class AmbientPipeline(
    private val context: Context,
    private val scope: CoroutineScope,
    val config: Config,
) {
    data class Config(
        val deviceId: String,
        val voiceHubUrl: String = "",  // e.g. http://voice-hub.local:10401
        val pyannoteUrl: String = "",  // e.g. http://voice-hub.local:8092 (speaker-id)
        val sttUrl: String = "",       // e.g. http://voice-hub.local:8000 (STT)
        val sttModel: String = "istupakov/parakeet-tdt-0.6b-v3-onnx",
        val voiceHubSecret: String? = null,
        val selfSpeakerId: String = "kai",
        val vadThreshold: Float = 0.5f,
        val minSpeechMs: Int = 400,
        val minSilenceMs: Int = 500,
        val maxSpeechS: Float = 30f,
        val preRollFrames: Int = 8, // ~256 ms at 512 samples / 16 kHz
    )

    private val tag = "AmbientPipeline"
    private val running = AtomicBoolean(false)

    // Wake-word one-shot. When a local wake word ("Okay Nabu") fires, the
    // VoiceAssistantEntity calls triggerWake(): the NEXT finalized utterance
    // (the command spoken after the wake word) is tagged with `wake_word` in
    // the /ambient_speech post, which makes voice-hub bypass the "is this for
    // Kai?" classifier and engage unconditionally. This is how the wake path
    // routes through Muninn instead of HA Assist. The flag self-expires so a
    // wake with no follow-up speech doesn't force-engage a later utterance.
    @Volatile private var pendingWake: String? = null
    @Volatile private var pendingWakeUntil = 0L

    // Bounded so a stalled HTTP path can't grow unbounded; oldest dropped.
    private val audioQueue = ArrayBlockingQueue<ByteArray>(200)
    private val workerJob: Job

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private val vad: SileroVad
    private var leftover = FloatArray(0)
    private val preRoll = ArrayDeque<FloatArray>(config.preRollFrames)
    private val speech = ArrayList<FloatArray>(256)
    private var inSpeech = false
    private val maxSpeechSamples = (config.maxSpeechS * SR).toInt()
    @Volatile private var lastDropLogMs = 0L

    init {
        vad = SileroVad(
            context = context,
            threshold = config.vadThreshold,
            minSilenceMs = config.minSilenceMs,
            sampleRate = SR,
        )
        running.set(true)
        workerJob = scope.launch(Dispatchers.Default) { runLoop() }
        Log.i(tag, "started device_id=${config.deviceId} voice_hub=${config.voiceHubUrl} self=${config.selfSpeakerId}")
    }

    /**
     * Arm the wake-word one-shot: the next finalized utterance is tagged as
     * wake-triggered (forwarded to Muninn with `wake_word`, gate bypassed).
     * Called by VoiceAssistantEntity on local wake-word detection.
     */
    fun triggerWake(phrase: String) {
        pendingWake = phrase
        pendingWakeUntil = System.currentTimeMillis() + WAKE_WINDOW_MS
        Log.i(tag, "wake armed: $phrase (window ${WAKE_WINDOW_MS}ms)")
    }

    /** Consume the wake one-shot if still within its window. */
    private fun consumeWake(): String? {
        val w = pendingWake ?: return null
        pendingWake = null
        return if (System.currentTimeMillis() <= pendingWakeUntil) w else null
    }

    /**
     * Hand off a chunk of int16 PCM @ 16k mono. Non-blocking; oldest
     * dropped if the worker has fallen behind.
     */
    fun submit(bytes: ByteArray, length: Int) {
        if (!running.get()) return
        val copy = bytes.copyOf(length)
        if (!audioQueue.offer(copy)) {
            val now = System.currentTimeMillis()
            if (now - lastDropLogMs > 60_000) {
                Log.w(tag, "audio queue full — dropping chunks")
                lastDropLogMs = now
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        audioQueue.clear()
        workerJob.cancel()
        try { vad.close() } catch (_: Throwable) {}
    }

    // ---------- worker loop ----------

    private suspend fun runLoop() {
        try {
            while (running.get()) {
                val chunk = audioQueue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                val arr = i16BytesToFloat(chunk)
                leftover = if (leftover.isEmpty()) arr else leftover + arr
                var off = 0
                while (leftover.size - off >= SileroVad.FRAME_SAMPLES) {
                    val frame = leftover.copyOfRange(off, off + SileroVad.FRAME_SAMPLES)
                    off += SileroVad.FRAME_SAMPLES
                    handleFrame(frame)
                }
                leftover = if (off == 0) leftover else leftover.copyOfRange(off, leftover.size)
            }
        } catch (t: Throwable) {
            Log.e(tag, "VAD loop died: ${t.message}", t)
        }
    }

    private fun handleFrame(frame: FloatArray) {
        if (!inSpeech) {
            if (preRoll.size == config.preRollFrames) preRoll.removeFirst()
            preRoll.addLast(frame)
        }
        val evt = vad.process(frame)
        if (inSpeech) {
            speech.add(frame)
            if (speech.sumOf { it.size } >= maxSpeechSamples) {
                finalize(speech.toList(), "max-len")
                vad.reset()
                inSpeech = false
                speech.clear()
                preRoll.clear()
                return
            }
        }
        when (evt) {
            SileroVad.Event.Start -> if (!inSpeech) {
                inSpeech = true
                speech.clear()
                speech.addAll(preRoll)
                speech.add(frame)
                preRoll.clear()
            }
            SileroVad.Event.End -> if (inSpeech) {
                val totalMs = speech.sumOf { it.size } * 1000 / SR
                if (totalMs >= config.minSpeechMs) {
                    finalize(speech.toList(), "vad-end")
                }
                inSpeech = false
                speech.clear()
            }
            null -> {}
        }
    }

    private fun finalize(frames: List<FloatArray>, reason: String) {
        if (frames.isEmpty()) return
        val totalSamples = frames.sumOf { it.size }
        val audio = FloatArray(totalSamples)
        var idx = 0
        for (f in frames) { System.arraycopy(f, 0, audio, idx, f.size); idx += f.size }
        val wav = encodeWav(audio, SR)
        val ms = audio.size * 1000 / SR
        val rms = rmsInt16(audio)
        scope.launch(Dispatchers.IO) { dispatch(wav, ms, reason, rms) }
    }

    private fun dispatch(wav: ByteArray, ms: Int, reason: String, rms: Int) {
        // Wake one-shot: if a wake word fired recently, this utterance is the
        // command spoken after it — tag it so voice-hub engages unconditionally.
        val wake = consumeWake()

        // 1) pyannote /identify — on error, treat as unknown.
        var uid = "unknown"
        var confidence: Float? = null
        try {
            val ident = postIdentify(wav)
            val u = ident.optString("user_id", "unknown")
            uid = if (u.isNullOrEmpty()) "unknown" else u
            if (ident.has("confidence") && !ident.isNull("confidence")) {
                confidence = ident.optDouble("confidence").toFloat()
            }
        } catch (e: Throwable) {
            Log.w(tag, "pyannote error: ${e.message}")
        }

        // Self-bleed: drop locally, never forward.
        if (uid == config.selfSpeakerId) {
            Log.d(tag, "self-bleed drop uid=$uid ms=$ms")
            return
        }

        // 2) STT (speaches). On error, drop — gate needs text.
        val transcript = try {
            postTranscribe(wav).trim()
        } catch (e: Throwable) {
            Log.w(tag, "STT error: ${e.message}")
            return
        }
        if (transcript.isEmpty()) {
            Log.d(tag, "empty transcript ms=$ms uid=$uid")
            return
        }

        // 3) /ambient_speech (multipart WAV + JSON)
        val body = try {
            postAmbientSpeech(wav, transcript, uid, confidence, rms, wake)
        } catch (e: Throwable) {
            Log.w(tag, "gate POST error: ${e.message}")
            return
        }

        val engage = body.optBoolean("engage", body.optBoolean("accepted", false))
        val text80 = transcript.take(80)
        if (engage) {
            Log.i(tag, "ENGAGE (${body.optString("engage_reason", "?")}) uid=$uid ms=$ms rms=$rms conf=${confidence ?: "?"} text=$text80")
        } else {
            Log.i(tag, "drop (${body.optString("drop_reason", "?")}) uid=$uid ms=$ms rms=$rms text=$text80")
        }
    }

    // ---------- HTTP helpers ----------

    private fun postIdentify(wav: ByteArray): JSONObject {
        val url = "${config.pyannoteUrl.trimEnd('/')}/identify"
        val req = Request.Builder()
            .url(url)
            .post(MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("audio", "utt.wav",
                    wav.toRequestBody("audio/wav".toMediaType()))
                .build())
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("identify HTTP ${resp.code}")
            val s = resp.body?.string() ?: throw RuntimeException("empty identify body")
            return JSONObject(s)
        }
    }

    private fun postTranscribe(wav: ByteArray): String {
        val url = "${config.sttUrl.trimEnd('/')}/v1/audio/transcriptions"
        val req = Request.Builder()
            .url(url)
            .post(MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", config.sttModel)
                .addFormDataPart("response_format", "text")
                .addFormDataPart("file", "utt.wav",
                    wav.toRequestBody("audio/wav".toMediaType()))
                .build())
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("STT HTTP ${resp.code}")
            return resp.body?.string() ?: ""
        }
    }

    private fun postAmbientSpeech(
        wav: ByteArray,
        transcript: String,
        uid: String,
        confidence: Float?,
        rms: Int,
        wakeWord: String?,
    ): JSONObject {
        // Room is sourced dynamically from RoomState (override > HA push >
        // cache). Read at POST time so an HA-area change propagates without
        // any restart of the pipeline.
        val room = RoomState.value
        val payload = JSONObject().apply {
            put("device_id", config.deviceId)
            put("transcript", transcript)
            if (uid != "unknown") put("pyannote_id", uid)
            if (confidence != null) put("confidence", confidence.toDouble())
            if (room.isNotEmpty()) put("room", room)
            put("rms", rms)
            if (wakeWord != null) put("wake_word", wakeWord)
        }
        val url = "${config.voiceHubUrl.trimEnd('/')}/ambient_speech"
        val reqBuilder = Request.Builder()
            .url(url)
            .post(MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("event", "event.json",
                    payload.toString().toByteArray()
                        .toRequestBody("application/json".toMediaType()))
                .addFormDataPart("audio", "utt.wav",
                    wav.toRequestBody("audio/wav".toMediaType()))
                .build())
        config.voiceHubSecret?.let { reqBuilder.header("X-Muninn-Voice-Secret", it) }
        http.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("gate HTTP ${resp.code}")
            val s = resp.body?.string()
            return if (s.isNullOrEmpty()) JSONObject() else JSONObject(s)
        }
    }

    companion object {
        private const val SR = 16000

        /** How long after a wake word the next utterance still counts as wake-triggered. */
        private const val WAKE_WINDOW_MS = 10_000L

        /** RMS of a float32 audio buffer ([-1, 1]) reported in int16 scale (0..32767). */
        private fun rmsInt16(audio: FloatArray): Int {
            if (audio.isEmpty()) return 0
            var sum = 0.0
            for (s in audio) sum += s.toDouble() * s.toDouble()
            val rms = kotlin.math.sqrt(sum / audio.size) * 32768.0
            return rms.toInt().coerceIn(0, 32767)
        }

        private fun i16BytesToFloat(bytes: ByteArray): FloatArray {
            val n = bytes.size / 2
            val out = FloatArray(n)
            var i = 0
            var j = 0
            while (i < n) {
                val lo = bytes[j].toInt() and 0xff
                val hi = bytes[j + 1].toInt() // sign-extended high byte
                val s = (hi shl 8) or lo
                out[i] = s / 32768f
                i++
                j += 2
            }
            return out
        }

        private fun encodeWav(audioF32: FloatArray, sr: Int): ByteArray {
            val pcm = ByteArrayOutputStream(44 + audioF32.size * 2)
            // Header (RIFF/WAVE, mono, 16-bit PCM)
            val dataLen = audioF32.size * 2
            val totalLen = 36 + dataLen
            pcm.write("RIFF".toByteArray())
            pcm.writeIntLE(totalLen)
            pcm.write("WAVE".toByteArray())
            pcm.write("fmt ".toByteArray())
            pcm.writeIntLE(16)            // fmt chunk size
            pcm.writeShortLE(1)           // PCM
            pcm.writeShortLE(1)           // channels
            pcm.writeIntLE(sr)
            pcm.writeIntLE(sr * 2)        // byte rate
            pcm.writeShortLE(2)           // block align
            pcm.writeShortLE(16)          // bits per sample
            pcm.write("data".toByteArray())
            pcm.writeIntLE(dataLen)
            for (f in audioF32) {
                val s = (f * 32768f).toInt().coerceIn(-32768, 32767)
                pcm.write(s and 0xff)
                pcm.write((s shr 8) and 0xff)
            }
            return pcm.toByteArray()
        }

        private fun ByteArrayOutputStream.writeIntLE(v: Int) {
            write(v and 0xff); write((v shr 8) and 0xff)
            write((v shr 16) and 0xff); write((v shr 24) and 0xff)
        }
        private fun ByteArrayOutputStream.writeShortLE(v: Int) {
            write(v and 0xff); write((v shr 8) and 0xff)
        }
    }
}
