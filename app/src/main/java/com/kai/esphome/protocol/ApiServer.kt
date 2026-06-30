package com.kai.esphome.protocol

import android.util.Log
import com.google.protobuf.MessageLite
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.ServerSocket

/**
 * TCP server that accepts ESPHome native API connections from Home Assistant.
 */
class ApiServer(
    private val port: Int,
    private val deviceName: String,
    private val messageRouter: MessageRouter,
    private val scope: CoroutineScope,
) {
    private val tag = "ApiServer"
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val connections = mutableListOf<ClientConnection>()

    val clientCount: Int get() = synchronized(connections) { connections.count { it.isConnected } }

    fun start() {
        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                // Retry bind in case previous socket hasn't fully closed
                var retries = 3
                while (retries > 0) {
                    try {
                        serverSocket = ServerSocket(port).apply {
                            reuseAddress = true
                        }
                        break
                    } catch (e: java.net.BindException) {
                        retries--
                        if (retries == 0) throw e
                        Log.w(tag, "Port $port busy, retrying in 1s ($retries left)")
                        kotlinx.coroutines.delay(1000)
                    }
                }
                Log.i(tag, "API server listening on port $port")

                while (isActive) {
                    val clientSocket = serverSocket?.accept() ?: break

                    val handler = object : MessageHandler {
                        override fun handleMessage(msg: MessageLite): List<MessageLite> {
                            return messageRouter.route(msg)
                        }
                    }

                    val connection = ClientConnection(
                        socket = clientSocket,
                        deviceName = deviceName,
                        handler = handler,
                        scope = scope,
                        onDisconnected = { conn ->
                            // Reset feature state ONLY when the last live client
                            // drops. After an unclean HA reboot the old (zombie)
                            // connection lingers until its read times out; if HA
                            // has already reconnected, firing the global teardown
                            // here would kill the live session's camera/voice/BLE.
                            val remaining = synchronized(connections) {
                                connections.remove(conn)
                                connections.count { it.isConnected }
                            }
                            if (remaining == 0) {
                                Log.i(tag, "Last client disconnected — resetting feature state")
                                messageRouter.onClientDisconnected()
                            } else {
                                Log.i(tag, "Client dropped; $remaining active connection(s) remain — feature state preserved")
                            }
                        }
                    )

                    synchronized(connections) { connections.add(connection) }
                    connection.start()
                }
            } catch (e: IOException) {
                if (isActive) {
                    Log.e(tag, "Server error: ${e.message}")
                }
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        try { serverSocket?.close() } catch (_: IOException) {}
        serverSocket = null
        synchronized(connections) {
            connections.forEach { it.close() }
            connections.clear()
        }
        Log.i(tag, "API server stopped")
    }

    fun broadcastMessage(msg: MessageLite) {
        scope.launch(Dispatchers.IO) {
            val active = synchronized(connections) {
                connections.filter { it.isConnected }
            }
            if (active.isEmpty()) {
                Log.d(tag, "Broadcast: no active connections")
                return@launch
            }
            for (conn in active) {
                conn.sendMessage(msg)
            }
        }
    }
}
