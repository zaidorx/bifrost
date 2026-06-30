package com.kai.esphome.feature.lightsync

import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Sends real-time pixel frames to a WLED device over UDP using the
 * DNRGB protocol (type 4) on port 21324.
 *
 * For a 32×32 matrix (1024 LEDs) a full frame needs 3 packets:
 * LED 0–488, 489–977, 978–1023. Packets are fire-and-forget; dropped
 * packets just cause a transient glitch on the next frame.
 *
 * Protocol detail (DNRGB, type=4):
 *   Byte 0:     0x04           protocol = DNRGB
 *   Byte 1:     0xFF           timeout (255 = stay in realtime mode)
 *   Byte 2-3:   start index    big-endian uint16
 *   Byte 4+:    R, G, B per LED
 *
 * Reference: https://kno.wled.ge/interfaces/udp-realtime/
 */
class WledMatrixController {

    companion object {
        private const val TAG = "WledMatrix"
        private const val PORT = 21324
        private const val TIMEOUT: Byte = -1  // 0xFF = stay in realtime mode

        /** Max LEDs per DNRGB packet (1467 + 4 header = 1471 bytes). */
        private const val MAX_LEDS_PER_PACKET = 489

        /** Total LEDs on a 32×32 matrix. */
        const val MATRIX_SIZE = 1024
    }

    private var socket: DatagramSocket? = null
    private var addr: InetAddress? = null

    /** Store the target IP. Opens a UDP socket lazily. */
    fun connect(ip: String) {
        addr = InetAddress.getByName(ip)
        if (socket == null) {
            socket = DatagramSocket()
        }
        Log.i(TAG, "WLED matrix target set to $ip")
    }

    /** Drop the target and release the socket. */
    fun disconnect() {
        exitRealtime()
        socket?.close()
        socket = null
        addr = null
    }

    /** Whether a target IP has been configured. */
    val isConnected: Boolean get() = addr != null

    /**
     * Send a full 32×32 frame to the matrix.
     *
     * @param pixels IntArray of size [MATRIX_SIZE] with ARGB-packed colours.
     *               Alpha is ignored; only R, G, B are sent.
     */
    fun sendFrame(pixels: IntArray) {
        val target = addr ?: return
        val sock = socket ?: return

        val frame = if (pixels.size == MATRIX_SIZE) pixels else {
            Log.w(TAG, "Expected $MATRIX_SIZE pixels, got ${pixels.size}")
            return
        }

        var offset = 0
        while (offset < MATRIX_SIZE) {
            val count = minOf(MAX_LEDS_PER_PACKET, MATRIX_SIZE - offset)
            // 4 header bytes + 3 bytes per LED
            val buf = ByteArray(4 + count * 3)
            buf[0] = 4                     // DNRGB
            buf[1] = TIMEOUT               // 0xFF
            buf[2] = (offset shr 8).toByte()   // start index high
            buf[3] = offset.toByte()            // start index low

            var i = 0
            while (i < count) {
                val pixel = frame[offset + i]
                buf[4 + i * 3] = ((pixel shr 16) and 0xFF).toByte()  // R
                buf[5 + i * 3] = ((pixel shr 8) and 0xFF).toByte()   // G
                buf[6 + i * 3] = (pixel and 0xFF).toByte()           // B
                i++
            }

            try {
                sock.send(DatagramPacket(buf, buf.size, target, PORT))
            } catch (e: Exception) {
                Log.e(TAG, "Error sending UDP frame: ${e.message}")
            }
            offset += count
        }
    }

    /** Send a WARLS exit packet to tell WLED to leave realtime mode. */
    fun exitRealtime() {
        val target = addr ?: return
        val sock = socket ?: return
        try {
            val buf = byteArrayOf(1, 0)  // WARLS, timeout=0
            sock.send(DatagramPacket(buf, buf.size, target, PORT))
        } catch (_: Exception) {}
    }

    /**
     * Set global brightness via WLED HTTP API.
     * Example: GET http://wled-ip/win&A=80
     */
    fun setBrightness(level: Int) {
        val target = addr ?: return
        val clamped = level.coerceIn(0, 255)
        try {
            val url = "http://${target.hostAddress}/win&A=$clamped"
            // Fire-and-forget via HTTP GET — we don't care about the response.
            Thread {
                try {
                    java.net.URL(url).openStream().close()
                } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
        } catch (_: Exception) {}
    }
}
