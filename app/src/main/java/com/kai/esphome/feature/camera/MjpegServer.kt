package com.kai.esphome.feature.camera

import android.util.Log
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

private const val BOUNDARY = "esphome-android-frame"
private const val FRAME_INTERVAL_MS = 200L // ~5 FPS

/**
 * Simple MJPEG-over-HTTP server for Frigate integration.
 * Serves a multipart/x-mixed-replace JPEG stream.
 *
 * Frigate config (via go2rtc):
 *   go2rtc:
 *     streams:
 *       android_cam:
 *         - ffmpeg:http://<phone-ip>:<port>/stream#video=copy
 */
class MjpegServer(
    private val port: Int,
    private val frameProvider: () -> ByteArray?,
) {
    private val tag = "MjpegServer"
    private var serverSocket: ServerSocket? = null
    private var running = false

    fun start() {
        running = true
        thread(name = "mjpeg-accept", isDaemon = true) {
            try {
                serverSocket = ServerSocket(port).apply { reuseAddress = true }
                Log.i(tag, "MJPEG server listening on port $port")

                while (running) {
                    val client = serverSocket?.accept() ?: break
                    thread(name = "mjpeg-client", isDaemon = true) {
                        handleClient(client)
                    }
                }
            } catch (e: IOException) {
                if (running) {
                    Log.e(tag, "MJPEG server error: ${e.message}")
                }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            // Read HTTP request (we don't actually parse it, just consume it)
            val input = socket.getInputStream()
            val buf = ByteArray(4096)
            input.read(buf)

            val output = socket.getOutputStream()
            // Send HTTP response headers
            val headers = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: multipart/x-mixed-replace; boundary=$BOUNDARY\r\n" +
                    "Cache-Control: no-cache\r\n" +
                    "Connection: close\r\n" +
                    "\r\n"
            output.write(headers.toByteArray())
            output.flush()

            // Stream frames
            while (running && !socket.isClosed) {
                val jpeg = frameProvider()
                if (jpeg != null) {
                    sendFrame(output, jpeg)
                }
                Thread.sleep(FRAME_INTERVAL_MS)
            }
        } catch (e: IOException) {
            // Client disconnected
            Log.d(tag, "MJPEG client disconnected")
        } finally {
            try { socket.close() } catch (_: IOException) {}
        }
    }

    private fun sendFrame(output: OutputStream, jpeg: ByteArray) {
        val header = "--$BOUNDARY\r\n" +
                "Content-Type: image/jpeg\r\n" +
                "Content-Length: ${jpeg.size}\r\n" +
                "\r\n"
        output.write(header.toByteArray())
        output.write(jpeg)
        output.write("\r\n".toByteArray())
        output.flush()
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: IOException) {}
        serverSocket = null
        Log.i(tag, "MJPEG server stopped")
    }
}
