package com.kai.esphome.feature.media

import android.os.Build
import android.os.Handler
import android.util.Log
import com.kai.esphome.BuildConfig
import com.kai.esphome.feature.sendspin.AudioRenderer
import com.kai.esphome.feature.sendspin.SendspinProtocol
import com.kai.esphome.feature.sendspin.SendspinServer
import com.kai.esphome.feature.sendspin.TimeFilter
import java.util.UUID

/**
 * Bridge between MediaPlayerEntity and the SendSpin protocol.
 * Owns the WebSocket server, protocol handler, audio renderer, and clock sync.
 * Posts all listener callbacks to the provided Handler for thread safety.
 */
class SendspinBridge(
    deviceName: String,
    private val handler: Handler,
    private val listener: SendspinProtocol.Listener,
) {
    private val tag = "SendspinBridge"

    private val clientId = generateClientId(deviceName)
    private val timeFilter = TimeFilter()
    private val audioRenderer = AudioRenderer(timeFilter)

    // Thread-safe listener wrapper that posts all callbacks to main thread
    private val threadSafeListener = object : SendspinProtocol.Listener {
        override fun onSendspinStreamStarted() {
            handler.post { listener.onSendspinStreamStarted() }
        }
        override fun onSendspinStreamEnded() {
            handler.post { listener.onSendspinStreamEnded() }
        }
        override fun onSendspinVolumeChanged(perceivedVolume: Int, muted: Boolean) {
            handler.post { listener.onSendspinVolumeChanged(perceivedVolume, muted) }
        }
        override fun onSendspinMetadataChanged(metadata: Map<String, Any?>) {
            handler.post { listener.onSendspinMetadataChanged(metadata) }
        }
    }

    private val protocol = SendspinProtocol(
        clientId = clientId,
        clientName = deviceName,
        audioRenderer = audioRenderer,
        timeFilter = timeFilter,
        listener = threadSafeListener,
        productName = Build.MODEL,
        manufacturer = Build.MANUFACTURER,
        softwareVersion = BuildConfig.VERSION_NAME,
    )
    private var server: SendspinServer? = null

    val port = SENDSPIN_PORT
    val isStreaming: Boolean get() = audioRenderer.isStreaming

    fun start() {
        try {
            val ws = SendspinServer(SENDSPIN_PORT, protocol)
            ws.start()
            server = ws
            Log.i(tag, "SendSpin bridge started: clientId=$clientId port=$SENDSPIN_PORT")
        } catch (e: Exception) {
            Log.e(tag, "Failed to start SendSpin server: ${e.message}", e)
        }
    }

    fun stop() {
        protocol.disconnect()
        audioRenderer.stop()
        try { server?.stop(1000) } catch (e: Exception) {
            Log.w(tag, "Error stopping WebSocket server: ${e.message}")
        }
        server = null
        Log.i(tag, "SendSpin bridge stopped")
    }

    /** Set volume from ESPHome side (linear 0.0-1.0). Converts and pushes to SendSpin. */
    fun setVolume(linearVolume: Float) {
        val perceived = linearToPerceived(linearVolume)
        protocol.setVolumeFromExternal(perceived)
    }

    /** Set mute from ESPHome side. Pushes to SendSpin. */
    fun setMuted(muted: Boolean) {
        protocol.setMutedFromExternal(muted)
    }

    /** Pause audio rendering entirely (stops AudioTrack; for non-announcement URL takeover). */
    fun pauseStream() {
        audioRenderer.pause()
    }

    /** Resume audio rendering after pause. */
    fun resumeStream() {
        audioRenderer.resume()
    }

    /** Attenuate SendSpin output for a voice-announcement overlay. */
    fun duck() {
        audioRenderer.setDucked(true)
    }

    /** Restore SendSpin output after announcement. */
    fun unduck() {
        audioRenderer.setDucked(false)
    }

    companion object {
        const val SENDSPIN_PORT = 8928

        /** ESPHome linear (0.0-1.0) → SendSpin perceived (0-100). */
        fun linearToPerceived(linear: Float): Int {
            if (linear <= 0f) return 0
            if (linear >= 1f) return 100
            return (Math.pow(linear.toDouble(), 1.0 / 2.5) * 100).toInt().coerceIn(0, 100)
        }

        /** SendSpin perceived (0-100) → ESPHome linear (0.0-1.0). */
        fun perceivedToLinear(perceived: Int): Float {
            if (perceived <= 0) return 0f
            if (perceived >= 100) return 1f
            return Math.pow(perceived / 100.0, 2.5).toFloat()
        }

        private fun generateClientId(deviceName: String): String {
            val seed = "sendspin-$deviceName"
            val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(seed.toByteArray())
            return UUID.nameUUIDFromBytes(bytes).toString()
        }
    }
}
