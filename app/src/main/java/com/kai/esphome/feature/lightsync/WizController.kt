package com.kai.esphome.feature.lightsync

import android.util.Log
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Sends color commands to WiZ smart bulbs over UDP (port 38899).
 *
 * The WiZ protocol is JSON-over-UDP, no authentication (local network).
 * Each bulb receives individual packets; for broadcast to all bulbs use
 * [broadcastColor] which sends to 255.255.255.255 (burst 5× for reliability).
 *
 * Rate limit: ~10-20 commands/sec per bulb (50-100ms min interval between
 * setPilot calls to the same IP). Different bulbs can be hit back-to-back.
 *
 * Reference: https://github.com/sbidy/pywizlight
 */
class WizController {

    companion object {
        private const val TAG = "WiZ"
        private const val PORT = 38899
        private const val BROADCAST_ADDR = "255.255.255.255"
    }

    private val socket: DatagramSocket by lazy { DatagramSocket() }

    /** Set a single bulb to an RGB color with brightness. */
    fun setColor(ip: String, r: Int, g: Int, b: Int, dimming: Int = 100) {
        val r1 = r.coerceIn(0, 255)
        val g1 = g.coerceIn(0, 255)
        val b1 = b.coerceIn(0, 255)
        val d = dimming.coerceIn(0, 100)

        val json = JSONObject().apply {
            put("method", "setPilot")
            put("params", JSONObject().apply {
                put("r", r1)
                put("g", g1)
                put("b", b1)
                put("dimming", d)
            })
        }
        sendUdp(json.toString(), ip)
    }

    /** Set a single bulb to a colour temperature (Kelvin) with brightness. */
    fun setWhite(ip: String, temp: Int, dimming: Int = 100) {
        val t = temp.coerceIn(1000, 10000)
        val d = dimming.coerceIn(0, 100)
        val json = JSONObject().apply {
            put("method", "setPilot")
            put("params", JSONObject().apply {
                put("temp", t)
                put("dimming", d)
            })
        }
        sendUdp(json.toString(), ip)
    }

    /** Turn a bulb on/off. */
    fun setPower(ip: String, on: Boolean) {
        val json = """{"method":"setPilot","params":{"state":$on}}"""
        sendUdp(json, ip)
    }

    /**
     * Set all bulbs in the house to the same RGB via UDP broadcast.
     * Bursts 5 copies for reliability (UDP broadcast is lossy).
     */
    fun broadcastColor(r: Int, g: Int, b: Int, dimming: Int = 100) {
        val r1 = r.coerceIn(0, 255)
        val g1 = g.coerceIn(0, 255)
        val b1 = b.coerceIn(0, 255)
        val d = dimming.coerceIn(0, 100)

        val json = JSONObject().apply {
            put("method", "setPilot")
            put("params", JSONObject().apply {
                put("r", r1)
                put("g", g1)
                put("b", b1)
                put("dimming", d)
            })
        }
        val payload = json.toString()
        // Burst for reliability
        repeat(5) { sendUdp(payload, BROADCAST_ADDR) }
    }

    /** Send a raw JSON command to a specific IP or broadcast. */
    private fun sendUdp(json: String, ip: String) {
        try {
            val buf = json.toByteArray(Charsets.UTF_8)
            val addr = InetAddress.getByName(ip)
            socket.send(DatagramPacket(buf, buf.size, addr, PORT))
        } catch (e: Exception) {
            Log.e(TAG, "Error sending to $ip: ${e.message}")
        }
    }

    /** Release the UDP socket. */
    fun close() {
        try { socket.close() } catch (_: Exception) {}
    }
}
