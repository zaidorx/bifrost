package com.kai.esphome.protocol

import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.proto.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Handles a single HA client connection to our ESPHome API server.
 */
class ClientConnection(
    private val socket: Socket,
    private val deviceName: String,
    private val handler: MessageHandler,
    private val scope: CoroutineScope,
    private val onDisconnected: (ClientConnection) -> Unit,
) {
    private val tag = "ClientConnection"
    private var job: Job? = null
    private var keepAliveJob: Job? = null
    private val writeLock = Any()

    @Volatile
    var isConnected = false
        private set

    fun start() {
        job = scope.launch(Dispatchers.IO) {
            try {
                socket.tcpNoDelay = true
                socket.keepAlive = true
                // Like real ESPHome firmware, WE drive keepalive: a heartbeat coroutine
                // sends a PingRequest every KEEPALIVE_INTERVAL_MS and HA answers with a
                // PingResponse, which lands in this read loop and resets soTimeout. So
                // READ_TIMEOUT_MS only fires when HA has genuinely gone away (rebooted,
                // updated, or vanished without a TCP FIN) and stops answering our pings —
                // instead of blocking here for ~2h until the kernel gives up. Without the
                // heartbeat an idle link (mic muted, no state changes) goes silent in both
                // directions and we'd wrongly reap a perfectly healthy connection.
                socket.soTimeout = READ_TIMEOUT_MS
                val input = BufferedInputStream(socket.getInputStream())
                isConnected = true
                Log.i(tag, "Client connected: ${socket.remoteSocketAddress}")
                startKeepAlive()

                while (isActive && !socket.isClosed) {
                    val frame = FrameCodec.readFrame(input) ?: break
                    processFrame(frame)
                }
            } catch (e: SocketTimeoutException) {
                Log.i(tag, "No data from HA in ${READ_TIMEOUT_MS}ms — dropping stale connection")
            } catch (e: IOException) {
                if (isActive) {
                    Log.d(tag, "Client connection error: ${e.message}")
                }
            } finally {
                isConnected = false
                keepAliveJob?.cancel()
                try { socket.close() } catch (_: IOException) {}
                Log.i(tag, "Client disconnected")
                // NB: feature-state teardown is decided by ApiServer (only when
                // the LAST live connection drops), so a dying zombie can't reset
                // state out from under a newer, healthy HA connection.
                onDisconnected(this@ClientConnection)
            }
        }
    }

    /**
     * Drive keepalive from the device side, like ESPHome firmware does. HA answers each
     * PingRequest with a PingResponse, whose arrival in the read loop resets soTimeout —
     * keeping an otherwise-idle link from tripping READ_TIMEOUT_MS and flapping.
     */
    private fun startKeepAlive() {
        keepAliveJob = scope.launch(Dispatchers.IO) {
            while (isActive && isConnected) {
                delay(KEEPALIVE_INTERVAL_MS)
                if (!isConnected) break
                sendMessage(Api.PingRequest.getDefaultInstance())
            }
        }
    }

    private fun processFrame(frame: FrameCodec.Frame) {
        val msg = MessageRegistry.parse(frame.messageType, frame.payload)
        if (msg == null) {
            Log.w(tag, "Unknown message type: ${frame.messageType}")
            return
        }

        // Handle handshake messages internally
        when (msg) {
            is Api.HelloRequest -> {
                Log.i(tag, "Hello from: ${msg.clientInfo}")
                sendMessage(Api.HelloResponse.newBuilder()
                    .setApiVersionMajor(1)
                    .setApiVersionMinor(11)
                    .setName(deviceName)
                    .setServerInfo("Bifrost 1.0.0")
                    .build())
                return
            }
            is Api.AuthenticationRequest -> {
                sendMessage(Api.AuthenticationResponse.getDefaultInstance())
                return
            }
            is Api.DisconnectRequest -> {
                sendMessage(Api.DisconnectResponse.getDefaultInstance())
                try { socket.close() } catch (_: IOException) {}
                return
            }
            is Api.PingRequest -> {
                sendMessage(Api.PingResponse.getDefaultInstance())
                return
            }
            is Api.GetTimeRequest -> {
                sendMessage(Api.GetTimeResponse.newBuilder()
                    .setEpochSeconds((System.currentTimeMillis() / 1000).toInt())
                    .build())
                return
            }
            // These subscriptions require no response
            is Api.SubscribeLogsRequest,
            is Api.SubscribeHomeassistantServicesRequest -> return
        }

        // Delegate to handler
        val responses = handler.handleMessage(msg)
        for (response in responses) {
            sendMessage(response)
        }
    }

    fun sendMessage(msg: MessageLite) {
        if (!isConnected || socket.isClosed) {
            Log.d(tag, "sendMessage skipped: connected=$isConnected closed=${socket.isClosed}")
            return
        }
        try {
            val messageType = MessageRegistry.getMessageType(msg)
            val payload = msg.toByteArray()
            val frameBytes = FrameCodec.encodeFrame(messageType, payload)
            synchronized(writeLock) {
                val out = socket.getOutputStream()
                out.write(frameBytes)
                out.flush()
            }
        } catch (e: IOException) {
            Log.w(tag, "Failed to send message: ${e.message}")
            isConnected = false
        } catch (e: IllegalArgumentException) {
            Log.w(tag, "Cannot send unknown message type: ${msg::class.java.simpleName}")
        }
    }

    fun close() {
        keepAliveJob?.cancel()
        try { socket.close() } catch (_: IOException) {}
        job?.cancel()
    }

    companion object {
        /** Drop a connection that sends nothing for this long despite our keepalive pings. */
        private const val READ_TIMEOUT_MS = 90_000
        /** Send a PingRequest to HA this often on an idle link; must be < READ_TIMEOUT_MS. */
        private const val KEEPALIVE_INTERVAL_MS = 20_000L
    }
}
