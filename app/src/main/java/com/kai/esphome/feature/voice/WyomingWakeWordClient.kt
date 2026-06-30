package com.kai.esphome.feature.voice

import android.util.Log
import kotlinx.coroutines.*
import kotlin.coroutines.coroutineContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket

/**
 * Wyoming protocol client for openWakeWord service.
 * Streams 16kHz 16-bit mono PCM audio to a Wyoming wake word server
 * and listens for detection events.
 *
 * Wire format:
 *   Send: JSON header line \n [data bytes] [payload bytes]
 *   Recv: JSON header line \n [data bytes] [payload bytes]
 */
class WyomingWakeWordClient(
    private val host: String,
    private val port: Int,
    @Volatile private var activeNames: List<String>,
    private val onDetection: (wakeWord: String) -> Unit,
) {
    private val tag = "WyomingWakeWord"
    private var socket: Socket? = null
    private var output: OutputStream? = null
    private var readerJob: Job? = null
    private var scope: CoroutineScope? = null

    @Volatile
    var isConnected = false
        private set

    fun start(scope: CoroutineScope) {
        this.scope = scope
        scope.launch(Dispatchers.IO) {
            connect()
        }
    }

    /**
     * Update the set of wake word model names Wyoming should listen for.
     * Reconnects so the new Detect event takes effect.
     */
    fun setActiveNames(names: List<String>) {
        if (names == activeNames) return
        activeNames = names
        scope?.launch(Dispatchers.IO) {
            try { socket?.close() } catch (_: Exception) {}
            connect()
        }
    }

    private fun connect() {
        try {
            socket?.close()
        } catch (_: Exception) {}

        try {
            val s = Socket(host, port)
            s.tcpNoDelay = true
            socket = s
            output = s.getOutputStream()
            isConnected = true
            Log.i(tag, "Connected to Wyoming wake word at $host:$port (active=$activeNames)")

            // Send detect event — tells the server which wake words to listen for
            sendEvent("detect", JSONObject().apply {
                put("names", JSONArray().apply { activeNames.forEach { put(it) } })
            })

            // Send audio-start
            sendEvent("audio-start", JSONObject().apply {
                put("rate", 16000)
                put("width", 2)
                put("channels", 1)
            })

            // Start reading detections
            readerJob = scope?.launch(Dispatchers.IO) {
                readLoop(BufferedInputStream(s.getInputStream()))
            }
        } catch (e: Exception) {
            Log.e(tag, "Connection failed: ${e.message}")
            isConnected = false
            // Retry after delay
            scope?.launch {
                delay(5000)
                if (isActive) connect()
            }
        }
    }

    /**
     * Send a raw 16kHz 16-bit mono PCM audio chunk to the wake word server.
     */
    fun sendAudio(pcmData: ByteArray, length: Int = pcmData.size) {
        if (!isConnected) return
        try {
            sendEvent("audio-chunk", JSONObject().apply {
                put("rate", 16000)
                put("width", 2)
                put("channels", 1)
            }, pcmData, length)
        } catch (e: Exception) {
            Log.w(tag, "Send audio failed: ${e.message}")
            isConnected = false
            // Reconnect
            scope?.launch(Dispatchers.IO) {
                delay(1000)
                connect()
            }
        }
    }

    private fun sendEvent(type: String, data: JSONObject?, payload: ByteArray? = null, payloadLength: Int = 0) {
        val out = output ?: return
        val header = JSONObject().apply {
            put("type", type)
            put("version", "1.0.0")
            if (data != null && data.length() > 0) {
                val dataStr = data.toString()
                put("data_length", dataStr.toByteArray().size)
            }
            val pLen = if (payload != null) payloadLength.coerceAtMost(payload.size) else 0
            if (pLen > 0) {
                put("payload_length", pLen)
            }
        }
        synchronized(out) {
            out.write(header.toString().toByteArray())
            out.write('\n'.code)
            if (data != null && data.length() > 0) {
                out.write(data.toString().toByteArray())
            }
            if (payload != null && payloadLength > 0) {
                out.write(payload, 0, payloadLength.coerceAtMost(payload.size))
            }
            out.flush()
        }
    }

    private suspend fun readLoop(input: BufferedInputStream) {
        try {
            val lineBuffer = StringBuilder()
            while (currentCoroutineContext().isActive) {
                // Read JSON header line
                lineBuffer.clear()
                while (true) {
                    val b = input.read()
                    if (b == -1) return // EOF
                    if (b == '\n'.code) break
                    lineBuffer.append(b.toChar())
                }

                if (lineBuffer.isEmpty()) continue

                val headerJson = JSONObject(lineBuffer.toString())
                val type = headerJson.optString("type", "")

                // Read data if present
                val dataLength = headerJson.optInt("data_length", 0)
                var dataJson: JSONObject? = null
                if (dataLength > 0) {
                    val dataBytes = ByteArray(dataLength)
                    var read = 0
                    while (read < dataLength) {
                        val n = input.read(dataBytes, read, dataLength - read)
                        if (n == -1) return
                        read += n
                    }
                    dataJson = JSONObject(String(dataBytes))
                } else {
                    dataJson = headerJson.optJSONObject("data")
                }

                // Read payload if present
                val payloadLength = headerJson.optInt("payload_length", 0)
                if (payloadLength > 0) {
                    val skip = ByteArray(payloadLength)
                    var read = 0
                    while (read < payloadLength) {
                        val n = input.read(skip, read, payloadLength - read)
                        if (n == -1) return
                        read += n
                    }
                }

                // Handle detection events
                if (type == "detection") {
                    val wakeWord = dataJson?.optString("name", "ok_nabu") ?: "ok_nabu"
                    Log.i(tag, "Wake word detected: $wakeWord")
                    onDetection(wakeWord)
                }
            }
        } catch (e: Exception) {
            if (currentCoroutineContext().isActive) {
                Log.w(tag, "Read loop error: ${e.message}")
            }
        } finally {
            isConnected = false
        }
    }

    fun stop() {
        readerJob?.cancel()
        readerJob = null
        isConnected = false
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        output = null
    }

    data class DiscoveredWakeWord(
        val id: String,
        val phrase: String,
        val languages: List<String>,
    )

    companion object {
        private const val TAG = "WyomingWakeWord"

        /**
         * One-shot connect to the Wyoming wake-word server, send `describe`,
         * parse the `info` reply and return the list of installed models.
         * Returns an empty list on any error — caller should fall back.
         */
        suspend fun discoverModels(host: String, port: Int): List<DiscoveredWakeWord> =
            withContext(Dispatchers.IO) {
                runCatching {
                    Socket(host, port).use { s ->
                        s.soTimeout = 5_000
                        val out = s.getOutputStream()
                        val input = BufferedInputStream(s.getInputStream())
                        // Send describe
                        val req = JSONObject().apply {
                            put("type", "describe")
                            put("version", "1.0.0")
                        }
                        out.write(req.toString().toByteArray())
                        out.write('\n'.code)
                        out.flush()
                        // Read header line
                        val sb = StringBuilder()
                        while (true) {
                            val b = input.read()
                            if (b == -1) return@withContext emptyList()
                            if (b == '\n'.code) break
                            sb.append(b.toChar())
                        }
                        val header = JSONObject(sb.toString())
                        if (header.optString("type") != "info") return@withContext emptyList()
                        val dataLen = header.optInt("data_length", 0)
                        if (dataLen <= 0) return@withContext emptyList()
                        val buf = readN(input, dataLen) ?: return@withContext emptyList()
                        val info = JSONObject(String(buf))
                        val out2 = mutableListOf<DiscoveredWakeWord>()
                        val wakes = info.optJSONArray("wake") ?: return@withContext emptyList()
                        for (i in 0 until wakes.length()) {
                            val provider = wakes.optJSONObject(i) ?: continue
                            val models = provider.optJSONArray("models") ?: continue
                            for (j in 0 until models.length()) {
                                val m = models.optJSONObject(j) ?: continue
                                val name = m.optString("name")
                                if (name.isEmpty()) continue
                                val phrase = m.optString("phrase", name)
                                val langs = mutableListOf<String>()
                                m.optJSONArray("languages")?.let { ja ->
                                    for (k in 0 until ja.length()) langs.add(ja.optString(k))
                                }
                                out2.add(DiscoveredWakeWord(name, phrase, langs))
                            }
                        }
                        out2.toList()
                    }
                }.onFailure { Log.w(TAG, "discoverModels failed: ${it.message}") }
                    .getOrDefault(emptyList())
            }

        private fun readN(input: InputStream, n: Int): ByteArray? {
            val buf = ByteArray(n)
            var read = 0
            while (read < n) {
                val r = input.read(buf, read, n - read)
                if (r == -1) return null
                read += r
            }
            return buf
        }
    }
}
