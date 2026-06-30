package com.kai.esphome.feature.sendspin

import android.util.Log
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/**
 * WebSocket server for SendSpin protocol.
 * MA (the server in SendSpin terms) connects to this endpoint.
 * Despite being a WebSocket server, we act as the SendSpin "client".
 */
class SendspinServer(
    port: Int,
    private val protocol: SendspinProtocol,
) : WebSocketServer(InetSocketAddress(port)) {

    private val tag = "SendspinServer"

    init {
        isReuseAddr = true
        // java-websocket sends ping every connectionLostTimeout/2 and considers
        // the peer dead after connectionLostTimeout seconds of silence. 10 gives
        // ~5s ping interval / 10s detection — fast enough to recover from MA
        // event-loop stalls without spamming pings under normal load.
        connectionLostTimeout = 10
    }

    override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
        val path = handshake.resourceDescriptor
        Log.i(tag, "Connection opened from ${conn.remoteSocketAddress} path=$path")
        if (path == "/sendspin" || path == "/") {
            protocol.onServerConnected(conn)
        } else {
            Log.w(tag, "Rejecting connection on unknown path: $path")
            conn.close(4000, "Unknown path")
        }
    }

    override fun onClose(conn: WebSocket, code: Int, reason: String?, remote: Boolean) {
        Log.i(tag, "Connection closed: code=$code reason=$reason remote=$remote")
        protocol.onServerDisconnected(conn)
    }

    override fun onMessage(conn: WebSocket, message: String) {
        protocol.onTextMessage(conn, message)
    }

    override fun onMessage(conn: WebSocket, message: ByteBuffer) {
        protocol.onBinaryMessage(conn, message)
    }

    override fun onError(conn: WebSocket?, ex: Exception) {
        Log.e(tag, "WebSocket error: ${ex.message}", ex)
    }

    override fun onStart() {
        Log.i(tag, "SendSpin WebSocket server started on port $port")
    }
}
