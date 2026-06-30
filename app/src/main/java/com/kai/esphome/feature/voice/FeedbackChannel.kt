package com.kai.esphome.feature.voice

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Engage-acknowledgement back-channel for the wake-word-free ambient path.
 *
 * In ambient mode the device only ever *uploads* audio (to voice-hub
 * `/ambient_speech` on the local-VAD path, or to vad-stream `/stream` on
 * the server-VAD path) — there is no signal telling it the gate decided to
 * respond. So when you say "Hey Butler, …" the device stays visually/audibly
 * dead until the TTS reply finally plays.
 *
 * This subscribes to voice-hub's Server-Sent-Events feed for THIS device
 * (`GET /feedback/stream?device_id=X`, served by FeedbackHub in
 * scripts/voice-hub/app.py) and fires [onEngage] the instant the gate
 * engages — letting the ambient path re-drive the same "listening" chime +
 * overlay the wake path already shows. The reply itself still arrives
 * independently via Muninn → TTS → this device's media_player.
 *
 * Best-effort + self-healing: one long-lived connection with `: ping`
 * heartbeats; on any drop we back off and reconnect. No buffering — a
 * missed event just means one missed chime.
 */
class FeedbackChannel(
    private val scope: CoroutineScope,
    private val deviceId: String,
    private val voiceHubUrl: String = DEFAULT_VOICE_HUB_URL,
    private val onEngage: (reason: String, persona: String?) -> Unit,
) {
    private val tag = "FeedbackChannel"
    private var job: Job? = null

    // No read timeout: the stream is indefinite and quiet between engages
    // (heartbeats keep it warm). Short connect timeout so reconnects after
    // a Wi-Fi blip are quick.
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun start() {
        if (job != null) return
        val url = "${voiceHubUrl.trimEnd('/')}/feedback/stream?device_id=$deviceId"
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    connectAndRead(url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(tag, "stream error: ${e.message}")
                }
                if (isActive) delay(RECONNECT_DELAY_MS)
            }
        }
    }

    private fun connectAndRead(url: String) {
        val req = Request.Builder().url(url)
            .header("Accept", "text/event-stream")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                Log.w(tag, "stream HTTP ${resp.code}")
                return
            }
            Log.i(tag, "connected ($deviceId @ $url)")
            val source = resp.body?.source() ?: return
            // SSE frames are line-oriented: `data:` carries our JSON,
            // `:`-prefixed lines are comments/heartbeats we ignore. Blank
            // lines separate events. readUtf8LineStrict blocks (no read
            // timeout) until the next line or the connection drops.
            while (!source.exhausted()) {
                val line = source.readUtf8LineStrict()
                if (line.startsWith("data:")) {
                    val payload = line.substring(5).trim()
                    if (payload.isNotEmpty()) handlePayload(payload)
                }
            }
        }
    }

    private fun handlePayload(payload: String) {
        try {
            val o = JSONObject(payload)
            val reason = o.optString("reason", "")
            val persona = if (o.isNull("persona")) null else o.optString("persona").ifEmpty { null }
            Log.i(tag, "engage feedback reason=$reason persona=$persona")
            onEngage(reason, persona)
        } catch (e: Exception) {
            Log.w(tag, "bad payload: $payload (${e.message})")
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    companion object {
        const val DEFAULT_VOICE_HUB_URL = ""  // e.g. http://voice-hub.local:10401
        private const val RECONNECT_DELAY_MS = 3000L
    }
}
