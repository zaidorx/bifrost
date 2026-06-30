package com.kai.esphome.feature.camera

import android.util.Log
import org.webrtc.VideoTrack
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Minimal RTSP server for streaming H.264 video over TCP interleaved RTP.
 * Designed for go2rtc consumption inside Docker (TCP only, no UDP).
 */
class RtspServer(
    private val port: Int,
    private val videoTrack: VideoTrack,
    private val captureWidth: Int = 640,
    private val captureHeight: Int = 480,
    private val rotationOverride: Int? = null,
) {
    private val tag = "RtspServer"
    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false

    private lateinit var encoder: H264Encoder
    private lateinit var packetizer: RtpPacketizer
    private val sessions = ConcurrentHashMap<String, RtspSession>()

    // Diagnostics — paired with H264Encoder's counters. If NALs are
    // emitted but not dispatched, the bottleneck is here, not the codec.
    private val nalsDispatched = AtomicLong(0)
    private val rtpPacketsSent = AtomicLong(0)
    private val describesServed = AtomicLong(0)

    fun start() {
        running = true
        packetizer = RtpPacketizer()

        // Start H.264 encoder — delivers NAL units to all PLAYING sessions.
        // Encoder dims must match the actual Camera2Capturer frame size, or
        // pre-allocated buffers overrun (IllegalArgumentException in
        // copyWithCropLetterbox).
        encoder = H264Encoder(
            width = captureWidth,
            height = captureHeight,
            rotationOverride = rotationOverride,
            onNalUnit = { data, isKeyFrame, timestampUs ->
                dispatchNalUnit(data, isKeyFrame, timestampUs)
            },
        )
        encoder.start()
        videoTrack.addSink(encoder)

        thread(name = "rtsp-accept", isDaemon = true) {
            try {
                serverSocket = ServerSocket(port).apply { reuseAddress = true }
                Log.i(tag, "RTSP server listening on port $port")

                while (running) {
                    val client = serverSocket?.accept() ?: break
                    thread(name = "rtsp-client", isDaemon = true) {
                        handleClient(client)
                    }
                }
            } catch (e: IOException) {
                if (running) Log.e(tag, "RTSP server error: ${e.message}")
            }
        }
    }

    private fun dispatchNalUnit(data: ByteArray, isKeyFrame: Boolean, timestampUs: Long) {
        nalsDispatched.incrementAndGet()
        if (sessions.isEmpty()) return

        // Clean up dead sessions (iterator-based removal for API 23 compat;
        // Map.Entry.removeIf is API 24).
        val deadIter = sessions.entries.iterator()
        while (deadIter.hasNext()) {
            if (deadIter.next().value.state == RtspSession.State.DONE) deadIter.remove()
        }

        // Send SPS/PPS before keyframes
        val sps = encoder.sps
        val pps = encoder.pps
        if (isKeyFrame && sps != null && pps != null) {
            val stapPackets = packetizer.packetizeStapA(sps, pps, timestampUs)
            for (session in sessions.values) {
                if (session.state == RtspSession.State.PLAYING) {
                    for (pkt in stapPackets) {
                        session.sendRtp(pkt); rtpPacketsSent.incrementAndGet()
                    }
                }
            }
        }

        val packets = packetizer.packetize(data, timestampUs, true)
        for (session in sessions.values) {
            if (session.state == RtspSession.State.PLAYING) {
                for (pkt in packets) {
                    session.sendRtp(pkt); rtpPacketsSent.incrementAndGet()
                }
            }
        }
    }

    fun snapshotStats(): String {
        val playing = sessions.values.count { it.state == RtspSession.State.PLAYING }
        return "rtsp: nalsDispatched=${nalsDispatched.get()} rtpSent=${rtpPacketsSent.get()} " +
                "describes=${describesServed.get()} sessions=${sessions.size} playing=$playing"
    }

    private fun handleClient(socket: Socket) {
        val clientAddr = socket.remoteSocketAddress
        Log.i(tag, "RTSP client connected: $clientAddr")
        // Prevent indefinite blocking when parser desyncs; 65s > typical keep-alive.
        try { socket.soTimeout = 65_000 } catch (_: IOException) {}
        try {
            // Single BufferedInputStream for BOTH interleaved binary frames and
            // text RTSP requests — never mix raw socket reads with a separate
            // reader wrapping the same stream (classic pipelined-request bug).
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            var sessionId: String? = null

            while (running && !socket.isClosed) {
                // Check first byte: '$' = interleaved data, else RTSP request
                val firstByte = input.read()
                if (firstByte < 0) break

                if (firstByte == 0x24) {
                    // Interleaved frame (RTCP from client) — skip it
                    val channel = input.read()
                    val lenHi = input.read()
                    val lenLo = input.read()
                    if (channel < 0 || lenHi < 0 || lenLo < 0) break
                    val len = (lenHi shl 8) or lenLo
                    var remaining = len.toLong()
                    while (remaining > 0) {
                        val s = input.skip(remaining)
                        if (s <= 0) break
                        remaining -= s
                    }
                    continue
                }

                // RTSP text request — read request line + headers from the
                // SAME BufferedInputStream so internal buffering stays consistent.
                val firstLineTail = readCrlfLine(input) ?: break
                val firstLine = firstByte.toChar() + firstLineTail
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readCrlfLine(input) ?: break
                    if (line.isEmpty()) break
                    val colonIdx = line.indexOf(':')
                    if (colonIdx > 0) {
                        headers[line.substring(0, colonIdx).trim().lowercase()] = line.substring(colonIdx + 1).trim()
                    }
                }

                val parts = firstLine.split(" ")
                if (parts.size < 2) continue
                val method = parts[0]
                val uri = parts[1]
                val cseq = headers["cseq"] ?: "0"

                when (method) {
                    "OPTIONS" -> {
                        sendRtspResponse(output, 200, cseq, mapOf(
                            "Public" to "OPTIONS, DESCRIBE, SETUP, PLAY, TEARDOWN, GET_PARAMETER"
                        ))
                    }
                    "DESCRIBE" -> {
                        // Wait for SPS/PPS with retries — encoder may not have
                        // started yet (lazy-start on first frame from camera)
                        if (!encoder.spsPpsReady) {
                            encoder.requestKeyframe()
                            val deadline = System.currentTimeMillis() + 10_000
                            while (!encoder.spsPpsReady && System.currentTimeMillis() < deadline) {
                                Thread.sleep(100)
                                if (!encoder.spsPpsReady) encoder.requestKeyframe()
                            }
                        }
                        if (!encoder.spsPpsReady) {
                            Log.w(tag, "DESCRIBE: SPS/PPS not ready after 10s, sending 503")
                            sendRtspResponse(output, 503, cseq)
                            continue
                        }
                        describesServed.incrementAndGet()
                        Log.i(tag, "DESCRIBE → SDP (${snapshotStats()})")
                        val sdp = buildSdp(socket, uri)
                        sendRtspResponse(output, 200, cseq, mapOf(
                            "Content-Type" to "application/sdp",
                            "Content-Base" to "$uri/",
                        ), sdp)
                    }
                    "SETUP" -> {
                        val transport = headers["transport"] ?: ""
                        // We only support TCP interleaved (Frigate/go2rtc path).
                        // If the client asked exclusively for UDP, reject honestly
                        // rather than claiming TCP and confusing the client.
                        val wantsTcp = transport.contains("TCP", ignoreCase = true) ||
                            transport.contains("interleaved", ignoreCase = true)
                        if (!wantsTcp) {
                            sendRtspResponse(output, 461, cseq) // Unsupported Transport
                            continue
                        }
                        val id = sessionId ?: Random.nextLong().toString(16).take(8)
                        sessionId = id

                        val session = RtspSession(id, socket)
                        sessions[id] = session
                        session.state = RtspSession.State.READY
                        session.transport = RtspSession.Transport.TCP_INTERLEAVED

                        sendRtspResponse(output, 200, cseq, mapOf(
                            "Session" to "$id;timeout=60",
                            "Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1",
                        ))
                    }
                    "PLAY" -> {
                        val session = sessionId?.let { sessions[it] }
                        if (session != null) {
                            session.state = RtspSession.State.PLAYING
                            encoder.requestKeyframe()
                            sendRtspResponse(output, 200, cseq, mapOf(
                                "Session" to sessionId!!,
                                "Range" to "npt=0.000-",
                            ))
                            Log.i(tag, "Session $sessionId PLAYING")
                        } else {
                            sendRtspResponse(output, 454, cseq) // Session Not Found
                        }
                    }
                    "TEARDOWN" -> {
                        sendRtspResponse(output, 200, cseq, mapOf(
                            "Session" to (sessionId ?: ""),
                        ))
                        sessionId?.let { cleanupSession(it) }
                        break
                    }
                    "GET_PARAMETER" -> {
                        // Keep-alive
                        sendRtspResponse(output, 200, cseq, mapOf(
                            "Session" to (sessionId ?: ""),
                        ))
                    }
                    else -> {
                        sendRtspResponse(output, 405, cseq) // Method Not Allowed
                    }
                }
            }
        } catch (e: IOException) {
            Log.d(tag, "RTSP client disconnected: $clientAddr")
        } catch (e: Exception) {
            Log.e(tag, "RTSP handler error: ${e.message}")
        } finally {
            val socketIter = sessions.entries.iterator()
            while (socketIter.hasNext()) {
                if (socketIter.next().value.socket == socket) socketIter.remove()
            }
            try { socket.close() } catch (_: IOException) {}
        }
    }

    /** Read one CRLF-terminated line from a BufferedInputStream.
     *  Returns null on EOF before any bytes. LF-only line endings are also accepted. */
    private fun readCrlfLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == 0x0A) return sb.toString() // LF terminates
            if (b == 0x0D) continue              // CR consumed
            sb.append(b.toChar())
        }
    }

    private fun buildSdp(socket: Socket, uri: String): String {
        val localIp = socket.localAddress.hostAddress ?: "0.0.0.0"
        val spropSets = "${encoder.spsBase64()},${encoder.ppsBase64()}"
        val profileLevelId = encoder.profileLevelId()

        return "v=0\r\n" +
                "o=- 0 0 IN IP4 $localIp\r\n" +
                "s=Android Camera\r\n" +
                "t=0 0\r\n" +
                "m=video 0 RTP/AVP 96\r\n" +
                "c=IN IP4 0.0.0.0\r\n" +
                "a=rtpmap:96 H264/90000\r\n" +
                "a=fmtp:96 packetization-mode=1;profile-level-id=$profileLevelId;sprop-parameter-sets=$spropSets\r\n" +
                "a=control:trackID=0\r\n"
    }

    private fun sendRtspResponse(
        output: OutputStream,
        status: Int,
        cseq: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
    ) {
        val statusText = when (status) {
            200 -> "OK"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            454 -> "Session Not Found"
            461 -> "Unsupported Transport"
            503 -> "Service Unavailable"
            else -> "OK"
        }
        val sb = StringBuilder()
        sb.append("RTSP/1.0 $status $statusText\r\n")
        sb.append("CSeq: $cseq\r\n")
        for ((key, value) in headers) {
            sb.append("$key: $value\r\n")
        }
        if (body != null) {
            sb.append("Content-Length: ${body.toByteArray().size}\r\n")
        }
        sb.append("\r\n")
        if (body != null) sb.append(body)

        synchronized(output) {
            output.write(sb.toString().toByteArray())
            output.flush()
        }
    }

    private fun cleanupSession(sessionId: String) {
        sessions.remove(sessionId)?.let { session ->
            session.state = RtspSession.State.DONE
            Log.i(tag, "Session $sessionId cleaned up")
        }
    }

    fun stop() {
        running = false
        sessions.keys.toList().forEach { cleanupSession(it) }
        videoTrack.removeSink(encoder)
        encoder.stop()
        try { serverSocket?.close() } catch (_: IOException) {}
        serverSocket = null
        Log.i(tag, "RTSP server stopped")
    }
}

/** Per-client RTSP session state. */
class RtspSession(
    val id: String,
    val socket: Socket,
) {
    enum class State { INIT, READY, PLAYING, DONE }
    enum class Transport { TCP_INTERLEAVED, UDP }

    var state: State = State.INIT
    var transport: Transport = Transport.TCP_INTERLEAVED
    private val output: OutputStream = socket.getOutputStream()

    fun sendRtp(rtpPacket: ByteArray) {
        if (state != State.PLAYING || socket.isClosed) return
        try {
            // TCP interleaved: $ + channel(0) + length(2) + RTP data
            val frame = ByteArray(4 + rtpPacket.size)
            frame[0] = 0x24 // '$'
            frame[1] = 0    // channel 0 (RTP video)
            frame[2] = (rtpPacket.size shr 8).toByte()
            frame[3] = (rtpPacket.size and 0xFF).toByte()
            System.arraycopy(rtpPacket, 0, frame, 4, rtpPacket.size)
            synchronized(output) {
                output.write(frame)
                output.flush()
            }
        } catch (e: IOException) {
            state = State.DONE
        }
    }
}
