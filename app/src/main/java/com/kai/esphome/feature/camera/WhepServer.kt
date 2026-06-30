package com.kai.esphome.feature.camera

import android.util.Log
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * WHEP (WebRTC-HTTP Egress Protocol) server.
 * go2rtc connects as a WHEP client: sends SDP offer, receives SDP answer.
 * LAN-only — no STUN/TURN needed, ICE candidates bundled in SDP.
 */
class WhepServer(
    private val port: Int,
    private val factory: PeerConnectionFactory,
    private val videoTrack: VideoTrack,
) {
    private val tag = "WhepServer"
    private var serverSocket: ServerSocket? = null
    private var running = false
    private val sessions = ConcurrentHashMap<String, PeerConnection>()

    fun start() {
        running = true
        thread(name = "whep-accept", isDaemon = true) {
            try {
                serverSocket = ServerSocket(port).apply { reuseAddress = true }
                Log.i(tag, "WHEP server listening on port $port")

                while (running) {
                    val client = serverSocket?.accept() ?: break
                    thread(name = "whep-client", isDaemon = true) {
                        handleClient(client)
                    }
                }
            } catch (e: IOException) {
                if (running) {
                    Log.e(tag, "WHEP server error: ${e.message}")
                }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            val input = socket.getInputStream().bufferedReader()

            // Read request line
            val requestLine = input.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1]

            // Read headers
            var contentLength = 0
            while (true) {
                val line = input.readLine() ?: break
                if (line.isEmpty()) break // end of headers
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            // Read body based on Content-Length
            val body = if (contentLength > 0) {
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(buf, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                String(buf, 0, read)
            } else ""

            when {
                method == "POST" && path == "/whep" -> handleWhepOffer(body, socket)
                method == "DELETE" && path.startsWith("/whep/") -> handleWhepDelete(path, socket)
                method == "OPTIONS" && path == "/whep" -> handleCors(socket)
                else -> sendResponse(socket, 404, "text/plain", "Not Found")
            }
        } catch (e: IOException) {
            Log.d(tag, "WHEP client disconnected")
        } catch (e: Exception) {
            Log.e(tag, "WHEP handler error: ${e.message}")
        } finally {
            try { socket.close() } catch (_: IOException) {}
        }
    }

    private fun handleWhepOffer(sdpOffer: String, socket: Socket) {
        if (sdpOffer.isEmpty()) {
            sendResponse(socket, 400, "text/plain", "Empty SDP")
            return
        }
        Log.d(tag, "Received SDP offer (${sdpOffer.length} chars)")

        val sessionId = UUID.randomUUID().toString().take(8)
        val gatheringComplete = CountDownLatch(1)

        val iceConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }

        val observer = object : PeerConnection.Observer {
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) {
                    gatheringComplete.countDown()
                }
            }
            override fun onIceCandidate(candidate: IceCandidate) {}
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                Log.d(tag, "[$sessionId] ICE: $state")
                if (state == PeerConnection.IceConnectionState.DISCONNECTED ||
                    state == PeerConnection.IceConnectionState.FAILED) {
                    cleanupSession(sessionId)
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: org.webrtc.MediaStream) {}
            override fun onRemoveStream(stream: org.webrtc.MediaStream) {}
            override fun onDataChannel(dc: org.webrtc.DataChannel) {}
            override fun onRenegotiationNeeded() {}
        }

        val pc = factory.createPeerConnection(iceConfig, observer)
        if (pc == null) {
            sendResponse(socket, 500, "text/plain", "Failed to create PeerConnection")
            return
        }

        sessions[sessionId] = pc

        // Set remote description BEFORE adding track.
        // The offer has a=recvonly; adding a track first creates a sendrecv
        // transceiver that conflicts with the remote recvonly in unified plan.
        val setRemoteLatch = CountDownLatch(1)
        var setRemoteError: String? = null
        pc.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() { setRemoteLatch.countDown() }
            override fun onSetFailure(error: String?) { setRemoteError = error; setRemoteLatch.countDown() }
            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onCreateFailure(error: String?) {}
        }, SessionDescription(SessionDescription.Type.OFFER, sdpOffer))

        if (!setRemoteLatch.await(5, TimeUnit.SECONDS) || setRemoteError != null) {
            Log.e(tag, "setRemoteDescription failed: $setRemoteError")
            cleanupSession(sessionId)
            sendResponse(socket, 400, "text/plain", "Invalid SDP offer: $setRemoteError")
            return
        }

        // Attach video track to the transceiver created by the remote offer's recvonly.
        // Using addTrack would create a NEW transceiver instead of reusing the existing one.
        // Also flip the direction to SEND_ONLY — setTrack alone leaves the
        // transceiver at its default (often INACTIVE after setRemoteDescription
        // with a recvonly offer), which produces an a=inactive answer and no
        // RTP is ever sent even though ICE connects fine.
        for (transceiver in pc.transceivers) {
            if (transceiver.mediaType == org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO) {
                transceiver.sender.setTrack(videoTrack, false)
                transceiver.direction = org.webrtc.RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
                break
            }
        }

        // Create answer
        val createAnswerLatch = CountDownLatch(1)
        var answerSdp: SessionDescription? = null
        var createError: String? = null
        pc.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) { answerSdp = sdp; createAnswerLatch.countDown() }
            override fun onCreateFailure(error: String?) { createError = error; createAnswerLatch.countDown() }
            override fun onSetSuccess() {}
            override fun onSetFailure(error: String?) {}
        }, MediaConstraints())

        if (!createAnswerLatch.await(5, TimeUnit.SECONDS) || answerSdp == null) {
            Log.e(tag, "createAnswer failed: $createError")
            cleanupSession(sessionId)
            sendResponse(socket, 500, "text/plain", "Failed to create answer")
            return
        }

        // Set local description
        val setLocalLatch = CountDownLatch(1)
        pc.setLocalDescription(object : SdpObserver {
            override fun onSetSuccess() { setLocalLatch.countDown() }
            override fun onSetFailure(error: String?) { setLocalLatch.countDown() }
            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onCreateFailure(error: String?) {}
        }, answerSdp!!)

        if (!setLocalLatch.await(5, TimeUnit.SECONDS)) {
            Log.e(tag, "setLocalDescription timed out")
            cleanupSession(sessionId)
            sendResponse(socket, 500, "text/plain", "Failed to set local description")
            return
        }

        // Wait for ICE gathering to complete (near-instant on LAN)
        if (!gatheringComplete.await(5, TimeUnit.SECONDS)) {
            Log.w(tag, "ICE gathering timed out, sending partial SDP")
        }

        // Return the answer with ICE candidates bundled
        val finalSdp = pc.localDescription?.description ?: answerSdp!!.description
        Log.i(tag, "[$sessionId] WHEP session created")

        sendResponse(
            socket, 201, "application/sdp", finalSdp,
            extraHeaders = "Location: /whep/$sessionId\r\n" +
                    "Access-Control-Allow-Origin: *\r\n" +
                    "Access-Control-Expose-Headers: Location\r\n"
        )
    }

    private fun handleWhepDelete(path: String, socket: Socket) {
        val sessionId = path.removePrefix("/whep/")
        cleanupSession(sessionId)
        sendResponse(socket, 200, "text/plain", "OK",
            extraHeaders = "Access-Control-Allow-Origin: *\r\n")
    }

    private fun handleCors(socket: Socket) {
        sendResponse(socket, 204, "text/plain", "",
            extraHeaders = "Access-Control-Allow-Origin: *\r\n" +
                    "Access-Control-Allow-Methods: POST, DELETE, OPTIONS\r\n" +
                    "Access-Control-Allow-Headers: Content-Type\r\n")
    }

    private fun cleanupSession(sessionId: String) {
        sessions.remove(sessionId)?.let { pc ->
            try {
                pc.dispose()
                Log.i(tag, "[$sessionId] Session cleaned up")
            } catch (e: Exception) {
                Log.w(tag, "[$sessionId] Cleanup error: ${e.message}")
            }
        }
    }

    private fun sendResponse(
        socket: Socket,
        status: Int,
        contentType: String,
        body: String,
        extraHeaders: String = "",
    ) {
        val statusText = when (status) {
            200 -> "OK"
            201 -> "Created"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            500 -> "Internal Server Error"
            else -> "OK"
        }
        val bodyBytes = body.toByteArray()
        val response = "HTTP/1.1 $status $statusText\r\n" +
                "Content-Type: $contentType\r\n" +
                "Content-Length: ${bodyBytes.size}\r\n" +
                extraHeaders +
                "Connection: close\r\n" +
                "\r\n"
        val output = socket.getOutputStream()
        output.write(response.toByteArray())
        output.write(bodyBytes)
        output.flush()
    }

    fun stop() {
        running = false
        // Clean up all sessions
        sessions.keys.toList().forEach { cleanupSession(it) }
        try { serverSocket?.close() } catch (_: IOException) {}
        serverSocket = null
        Log.i(tag, "WHEP server stopped")
    }
}
