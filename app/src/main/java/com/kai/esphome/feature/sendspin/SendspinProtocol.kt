package com.kai.esphome.feature.sendspin

import android.util.Base64
import android.util.Log
import org.java_websocket.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.Timer
import java.util.TimerTask

/**
 * SendSpin protocol handler. Manages the handshake, clock sync,
 * audio streaming, and command dispatch for a single server connection.
 *
 * Despite the naming (server connects to us), in SendSpin terms
 * we are the "client" (player device) and MA is the "server".
 */
class SendspinProtocol(
    private val clientId: String,
    private val clientName: String,
    private val audioRenderer: AudioRenderer,
    private val timeFilter: TimeFilter,
    private val listener: Listener?,
    private val productName: String? = null,
    private val manufacturer: String? = null,
    private val softwareVersion: String? = null,
) {
    /** Callback interface for stream lifecycle and volume events. */
    interface Listener {
        fun onSendspinStreamStarted()
        fun onSendspinStreamEnded()
        fun onSendspinVolumeChanged(perceivedVolume: Int, muted: Boolean)
        /** Delta update of Now Playing metadata. Only fields the server sent this time appear. */
        fun onSendspinMetadataChanged(metadata: Map<String, Any?>) {}
    }

    /** Merged Now Playing metadata. Keys present = server has supplied a value. */
    private val nowPlaying = mutableMapOf<String, Any?>()
    val nowPlayingSnapshot: Map<String, Any?> get() = nowPlaying.toMap()
    private val tag = "SendspinProtocol"

    private var activeConnection: WebSocket? = null
    private var serverId: String? = null
    private var timeSyncTimer: Timer? = null
    // Debounces stream/end so that a stream/start arriving within the
    // grace window keeps the existing renderer alive (warm restart),
    // avoiding the 300-600 ms startup-alignment silence on every track
    // change or MA Queue Flow transition.
    private var pendingStopTimer: Timer? = null
    private val streamEndDebounceMs = 2000L

    // Player state
    var volume: Int = 100        // 0-100 perceived loudness
        private set
    var muted: Boolean = false
        private set
    var syncState: String = "synchronized"
        private set

    // Binary message types
    companion object {
        const val MSG_TYPE_PLAYER_AUDIO = 4
        const val MSG_TYPE_ARTWORK_0 = 8
        const val MSG_TYPE_VISUALIZER = 16

        const val PROTOCOL_VERSION = 1

        private val METADATA_STRING_FIELDS = listOf(
            "title", "artist", "album", "album_artist", "artwork_url",
        )
        private val METADATA_INT_FIELDS = listOf("year", "track")
        private val METADATA_BOOL_FIELDS = listOf("shuffle", "repeat")
    }

    fun onServerConnected(conn: WebSocket) {
        // If we already have a connection, check priority
        activeConnection?.let { existing ->
            if (existing.isOpen) {
                Log.i(tag, "Replacing existing connection with new one")
                existing.close(1000, "Replaced by new server")
            }
        }
        activeConnection = conn
        sendClientHello(conn)
    }

    fun onServerDisconnected(conn: WebSocket) {
        if (conn == activeConnection) {
            // MA regularly opens multiple short-lived WebSocket sessions
            // around stream transitions (discovery handshakes, reconnects).
            // Flushing the audio pipeline on every disconnect introduced an
            // audible glitch at each reconnect. Only clear connection-level
            // state here; the in-flight audio queue keeps draining. A real
            // stream termination arrives via stream/end or group/update,
            // which are the only events that tear down the renderer.
            Log.i(tag, "Server disconnected (keeping audio pipeline for reconnect)")
            activeConnection = null
            serverId = null
            stopTimeSync()
        }
    }

    fun onTextMessage(conn: WebSocket, message: String) {
        try {
            val json = JSONObject(message)
            val type = json.getString("type")
            val payload = json.optJSONObject("payload") ?: JSONObject()


            when (type) {
                "server/hello" -> handleServerHello(conn, payload)
                "server/time" -> handleServerTime(payload)
                "server/command" -> handleServerCommand(conn, payload)
                "server/state" -> handleServerState(payload)
                "group/update" -> handleGroupUpdate(payload)
                "stream/start" -> handleStreamStart(payload)
                "stream/clear" -> handleStreamClear(payload)
                "stream/end" -> handleStreamEnd(payload)
                else -> Log.d(tag, "Unknown message type: $type")
            }
        } catch (e: Exception) {
            Log.e(tag, "Error parsing text message: ${e.message}")
        }
    }

    fun onBinaryMessage(conn: WebSocket, buffer: ByteBuffer) {
        if (buffer.remaining() < 9) return // minimum: 1 byte type + 8 bytes timestamp

        val msgType = buffer.get().toInt() and 0xFF
        val timestampUs = buffer.long  // int64 big-endian server timestamp

        when (msgType) {
            MSG_TYPE_PLAYER_AUDIO -> {
                val audioData = ByteArray(buffer.remaining())
                buffer.get(audioData)
                audioRenderer.enqueue(timestampUs, audioData)
            }
            in MSG_TYPE_ARTWORK_0..MSG_TYPE_ARTWORK_0 + 3 -> {
                // Artwork channels 0-3 — ignore for now
            }
            MSG_TYPE_VISUALIZER -> {
                // Visualizer data — ignore for now
            }
            else -> Log.d(tag, "Unknown binary message type: $msgType")
        }
    }

    // --- Handshake ---

    private fun sendClientHello(conn: WebSocket) {
        val supportedFormats = JSONArray().apply {
            // 48 kHz FLAC first: Pixel 6a audio HAL runs at 48 kHz, so
            // asking for 44.1 kHz makes AudioFlinger resample between
            // every chunk boundary — a likely source of the "frames
            // overlapping" phase artifacts we saw on Android (LVA, which
            // matches the HAL rate natively, doesn't have these).
            put(JSONObject().apply {
                put("codec", "flac")
                put("channels", 2)
                put("sample_rate", 48000)
                put("bit_depth", 16)
            })
            put(JSONObject().apply {
                put("codec", "flac")
                put("channels", 2)
                put("sample_rate", 44100)
                put("bit_depth", 16)
            })
            // PCM — uncompressed, no decoder needed (most reliable)
            put(JSONObject().apply {
                put("codec", "pcm")
                put("channels", 2)
                put("sample_rate", 44100)
                put("bit_depth", 16)
            })
            put(JSONObject().apply {
                put("codec", "pcm")
                put("channels", 2)
                put("sample_rate", 48000)
                put("bit_depth", 16)
            })
            put(JSONObject().apply {
                put("codec", "pcm")
                put("channels", 2)
                put("sample_rate", 44100)
                put("bit_depth", 24)
            })
            put(JSONObject().apply {
                put("codec", "pcm")
                put("channels", 2)
                put("sample_rate", 48000)
                put("bit_depth", 24)
            })
            // Opus — lossy, low bandwidth. Spec requires all three codecs.
            put(JSONObject().apply {
                put("codec", "opus")
                put("channels", 2)
                put("sample_rate", 48000)
                put("bit_depth", 16)
            })
        }

        val playerSupport = JSONObject().apply {
            put("supported_formats", supportedFormats)
            put("buffer_capacity", audioRenderer.bufferCapacity)
            put("supported_commands", JSONArray().apply {
                put("volume")
                put("mute")
            })
        }

        val deviceInfo = JSONObject().apply {
            productName?.takeIf { it.isNotBlank() }?.let { put("product_name", it) }
            manufacturer?.takeIf { it.isNotBlank() }?.let { put("manufacturer", it) }
            softwareVersion?.takeIf { it.isNotBlank() }?.let { put("software_version", it) }
        }

        val msg = JSONObject().apply {
            put("type", "client/hello")
            put("payload", JSONObject().apply {
                put("version", PROTOCOL_VERSION)
                put("client_id", clientId)
                put("name", clientName)
                if (deviceInfo.length() > 0) put("device_info", deviceInfo)
                put("supported_roles", JSONArray().apply {
                    put("player@v1")
                    put("metadata@v1")
                })
                put("player@v1_support", playerSupport)
            })
        }

        conn.send(msg.toString())
        Log.i(tag, "Sent client/hello: clientId=$clientId name=$clientName")
    }

    private fun handleServerHello(conn: WebSocket, payload: JSONObject) {
        val newServerId = payload.optString("server_id", "unknown")
        val sameServer = serverId != null && serverId == newServerId
        serverId = newServerId
        val activeRoles = payload.optJSONArray("active_roles")
        val reason = payload.optString("connection_reason", "discovery")

        Log.i(tag, "Server hello: serverId=$serverId activeRoles=$activeRoles reason=$reason sameServer=$sameServer")

        if (activeRoles == null || !containsRole(activeRoles, "player@v1")) {
            Log.w(tag, "Server did not activate player@v1 — no audio will flow (activeRoles=$activeRoles)")
        }

        // Send initial client state
        sendClientState(conn)

        // Start clock synchronization. If this is a reconnect to the same
        // server (MA opens fresh WS sessions around transitions), keep the
        // already-converged Kalman state — same process, same CLOCK_MONOTONIC,
        // so the offset/drift estimates are still valid. Resetting on every
        // reconnect forced Kalman to re-converge from scratch, which was
        // costing 30+ s of startup silence + a 3 s lead per first chunk.
        startTimeSync(conn, resetFilter = !sameServer)
    }

    private fun sendClientState(conn: WebSocket) {
        val msg = JSONObject().apply {
            put("type", "client/state")
            put("payload", JSONObject().apply {
                put("state", syncState)
                put("player", JSONObject().apply {
                    put("volume", volume)
                    put("muted", muted)
                    put("static_delay_ms", audioRenderer.staticDelayMs)
                    // Mandatory for players as of the Sendspin RC: startup lead
                    // (codec/DAC warmup) and the ongoing jitter-buffer floor.
                    put("required_lead_time_ms", audioRenderer.requiredLeadTimeMs)
                    put("min_buffer_ms", audioRenderer.minBufferMs)
                    put("supported_commands", JSONArray().apply {
                        put("set_static_delay")
                    })
                })
            })
        }
        conn.send(msg.toString())
    }

    // --- Clock Synchronization ---

    private fun startTimeSync(conn: WebSocket, resetFilter: Boolean = true) {
        stopTimeSync()
        if (resetFilter) {
            timeFilter.reset()
        } else {
            Log.i(tag, "Time sync: keeping Kalman state across WS reconnect (samples=${timeFilter.sampleCount}, err=${timeFilter.stdErrUs.toInt()}us)")
        }

        // Burst 10 samples at 100 ms intervals so the Kalman filter
        // converges in ~1 s, then drop to 1 Hz for ongoing drift
        // tracking. Without the burst, first-chunk alignment waits many
        // seconds for sync and audio starts that much later.
        val timer = Timer("sendspin-timesync", true)
        timeSyncTimer = timer
        for (i in 0 until 10) {
            timer.schedule(object : TimerTask() {
                override fun run() {
                    try { sendClientTime(conn) }
                    catch (e: Exception) { Log.e(tag, "Time sync error: ${e.message}") }
                }
            }, i * 100L)
        }
        timer.scheduleAtFixedRate(object : TimerTask() {
            override fun run() {
                try { sendClientTime(conn) }
                catch (e: Exception) { Log.e(tag, "Time sync error: ${e.message}") }
            }
        }, 1100L, 1000L)
    }

    private fun stopTimeSync() {
        timeSyncTimer?.cancel()
        timeSyncTimer = null
    }

    private fun sendClientTime(conn: WebSocket) {
        if (!conn.isOpen) return
        val nowUs = timeFilter.clientTimeUs()
        val msg = JSONObject().apply {
            put("type", "client/time")
            put("payload", JSONObject().apply {
                put("client_transmitted", nowUs)
            })
        }
        conn.send(msg.toString())
    }

    private fun handleServerTime(payload: JSONObject) {
        val clientTx = payload.getLong("client_transmitted")
        val serverRx = payload.getLong("server_received")
        val serverTx = payload.getLong("server_transmitted")
        val clientRx = timeFilter.clientTimeUs()

        timeFilter.update(clientTx, serverRx, serverTx, clientRx)

        // Update sync state
        val newState = if (timeFilter.isSynchronized) "synchronized" else "error"
        if (newState != syncState) {
            syncState = newState
            activeConnection?.let { sendClientState(it) }
        }
    }

    // --- Server Commands ---

    private fun handleServerCommand(conn: WebSocket, payload: JSONObject) {
        val player = payload.optJSONObject("player") ?: return
        val command = player.optString("command", "")

        when (command) {
            "volume" -> {
                volume = player.optInt("volume", volume).coerceIn(0, 100)
                // Convert perceived 0-100 to amplitude 0.0-1.0 using perceptual curve
                val amplitude = perceivedToAmplitude(volume)
                audioRenderer.setVolume(amplitude)
                Log.i(tag, "Volume set to $volume (amplitude=$amplitude)")
            }
            "mute" -> {
                muted = player.optBoolean("mute", muted)
                audioRenderer.setMuted(muted)
                Log.i(tag, "Mute set to $muted")
            }
            "set_static_delay" -> {
                val delayMs = player.optInt("static_delay_ms", 0)
                audioRenderer.staticDelayMs = delayMs
                Log.i(tag, "Static delay set to ${delayMs}ms")
            }
        }

        // Acknowledge state change
        sendClientState(conn)
        listener?.onSendspinVolumeChanged(volume, muted)
    }

    private fun handleServerState(payload: JSONObject) {
        val metadata = payload.optJSONObject("metadata") ?: return
        mergeMetadata(metadata)
    }

    /**
     * Per spec, server/state metadata fields are delta updates — only keys
     * actually present in the message should be merged. Missing keys mean
     * "no change" (NOT "clear the field").
     */
    private fun mergeMetadata(metadata: JSONObject) {
        val changed = mutableMapOf<String, Any?>()
        for (field in METADATA_STRING_FIELDS) {
            if (!metadata.has(field)) continue
            val value = if (metadata.isNull(field)) null else metadata.optString(field, "")
            if (nowPlaying[field] != value) {
                nowPlaying[field] = value
                changed[field] = value
            }
        }
        for (field in METADATA_INT_FIELDS) {
            if (!metadata.has(field)) continue
            val value = if (metadata.isNull(field)) null else metadata.optInt(field, 0)
            if (nowPlaying[field] != value) {
                nowPlaying[field] = value
                changed[field] = value
            }
        }
        for (field in METADATA_BOOL_FIELDS) {
            if (!metadata.has(field)) continue
            val value = if (metadata.isNull(field)) null else metadata.optBoolean(field, false)
            if (nowPlaying[field] != value) {
                nowPlaying[field] = value
                changed[field] = value
            }
        }
        metadata.optJSONObject("progress")?.let { progress ->
            val trackProgress = progress.optInt("track_progress", -1).takeIf { it >= 0 }
            val trackDuration = progress.optInt("track_duration", -1).takeIf { it >= 0 }
            val playbackSpeed = if (progress.has("playback_speed"))
                progress.optDouble("playback_speed", 1.0) else null
            if (trackProgress != null && nowPlaying["progress_ms"] != trackProgress) {
                nowPlaying["progress_ms"] = trackProgress
                changed["progress_ms"] = trackProgress
            }
            if (trackDuration != null && nowPlaying["duration_ms"] != trackDuration) {
                nowPlaying["duration_ms"] = trackDuration
                changed["duration_ms"] = trackDuration
            }
            if (playbackSpeed != null && nowPlaying["playback_speed"] != playbackSpeed) {
                nowPlaying["playback_speed"] = playbackSpeed
                changed["playback_speed"] = playbackSpeed
            }
        }
        if (metadata.has("timestamp")) {
            nowPlaying["metadata_timestamp_us"] = metadata.optLong("timestamp", 0L)
        }

        if ("title" in changed || "artist" in changed) {
            Log.i(tag, "Now playing: ${nowPlaying["artist"] ?: "?"} — ${nowPlaying["title"] ?: "?"}")
        }
        if (changed.isNotEmpty()) listener?.onSendspinMetadataChanged(changed)
    }

    // --- Group ---

    private fun handleGroupUpdate(payload: JSONObject) {
        val playbackState = payload.optString("playback_state", "")
        val groupName = payload.optString("group_name", "")
        val groupId = payload.optString("group_id", "")
        Log.i(tag, "Group update: state=$playbackState name=$groupName id=$groupId")

        // Mirror LVA: when MA pauses the group, drop the pipeline contents
        // instantly. Without this, AudioTrack keeps draining ~1 s of HAL
        // buffer (laggy stop), and on resume the splice logic sees a multi-
        // second positive offset against stale nextExpectedTsUs — which the
        // 500 ms silence-fill cap can't bridge, so the HAL has to rebuild
        // its pre-roll from scratch (the 15-20 s resume delay).
        if (playbackState.isNotEmpty() && playbackState != "playing" &&
            audioRenderer.isStreaming
        ) {
            audioRenderer.clearBuffers()
            Log.i(tag, "Group paused/stopped — cleared pipeline for fast resume")
        }
    }

    // --- Audio Stream ---

    private fun handleStreamStart(payload: JSONObject) {
        // A new stream_start means the existing renderer should keep running;
        // cancel any pending stream_end teardown so we take the warm-restart
        // path in configureStream (audioTrack stays alive).
        pendingStopTimer?.cancel()
        pendingStopTimer = null

        val player = payload.optJSONObject("player") ?: run {
            Log.w(tag, "stream/start missing player object: $payload")
            return
        }
        val codec = player.optString("codec", "flac")
        val sampleRate = player.optInt("sample_rate", 44100)
        val channels = player.optInt("channels", 2)
        val bitDepth = player.optInt("bit_depth", 16)
        val headerB64 = player.optString("codec_header", "")
        val codecHeader = if (headerB64.isNotEmpty()) {
            Base64.decode(headerB64, Base64.DEFAULT)
        } else null

        Log.i(tag, "Stream start: $codec ${sampleRate}Hz ${channels}ch ${bitDepth}bit headerLen=${codecHeader?.size ?: 0}")
        if (codecHeader != null) {
            Log.d(tag, "Codec header hex: ${codecHeader.take(64).joinToString("") { "%02x".format(it) }}")
        }
        audioRenderer.configureStream(codec, sampleRate, channels, bitDepth, codecHeader)
        listener?.onSendspinStreamStarted()
    }

    private fun handleStreamClear(payload: JSONObject) {
        val roles = payload.optJSONArray("roles")
        if (roles == null || containsRole(roles, "player")) {
            audioRenderer.clearBuffers()
            Log.i(tag, "Stream clear (player)")
        }
    }

    private fun handleStreamEnd(payload: JSONObject) {
        val roles = payload.optJSONArray("roles")
        if (roles == null || containsRole(roles, "player")) {
            // Mirror LVA: a stream_end is a "stop producing audio" signal,
            // not a "tear down the audio stack" signal. Clear buffers and
            // reset alignment state, but keep AudioTrack and the decoder
            // alive. That way a later stream_start takes the warm-restart
            // path and resumes in ~1 s instead of ~15-30 s (cold rebuild +
            // Kalman reconvergence + 3 s first-chunk silence lead). The
            // debounce is retained as a small grace window so that MA's
            // track-change stream_end/stream_start pairs (within ~1 s) are
            // a no-op on the pipeline rather than even a buffer clear.
            pendingStopTimer?.cancel()
            val t = Timer("sendspin-stop-debounce", true)
            pendingStopTimer = t
            t.schedule(object : TimerTask() {
                override fun run() {
                    audioRenderer.clearBuffers()
                    Log.i(tag, "Stream end (player) — debounce fired, buffers cleared (AudioTrack kept alive)")
                    listener?.onSendspinStreamEnded()
                    pendingStopTimer = null
                }
            }, streamEndDebounceMs)
            Log.i(tag, "Stream end (player) — scheduled clear in ${streamEndDebounceMs}ms")
        }
    }

    private fun containsRole(arr: JSONArray, role: String): Boolean {
        for (i in 0 until arr.length()) {
            if (arr.getString(i) == role) return true
        }
        return false
    }

    // --- Disconnect ---

    fun sendGoodbye(reason: String = "shutdown") {
        val conn = activeConnection ?: return
        val msg = JSONObject().apply {
            put("type", "client/goodbye")
            put("payload", JSONObject().apply {
                put("reason", reason)
            })
        }
        try { conn.send(msg.toString()) } catch (_: Exception) {}
    }

    fun disconnect() {
        sendGoodbye("shutdown")
        stopTimeSync()
        activeConnection?.close(1000, "Client shutdown")
        activeConnection = null
        serverId = null
    }

    val isConnected: Boolean get() = activeConnection?.isOpen == true

    /** Push volume from ESPHome side to SendSpin protocol state. */
    fun setVolumeFromExternal(perceived: Int) {
        volume = perceived.coerceIn(0, 100)
        audioRenderer.setVolume(perceivedToAmplitude(volume))
        activeConnection?.let { sendClientState(it) }
    }

    /** Push mute from ESPHome side to SendSpin protocol state. */
    fun setMutedFromExternal(m: Boolean) {
        muted = m
        audioRenderer.setMuted(m)
        activeConnection?.let { sendClientState(it) }
    }

    /**
     * Convert perceived volume (0-100) to amplitude (0.0-1.0).
     * Uses power curve: amplitude = (volume/100)^2.5
     * So volume 50 ≈ 18% amplitude (perceived as ~50% loudness).
     */
    private fun perceivedToAmplitude(volume: Int): Float {
        if (volume <= 0) return 0f
        if (volume >= 100) return 1f
        return Math.pow(volume / 100.0, 2.5).toFloat()
    }
}
