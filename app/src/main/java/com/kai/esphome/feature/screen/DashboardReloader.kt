package com.kai.esphome.feature.screen

import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * Reloads the HA dashboard WebView whenever Home Assistant RE-connects to this
 * device — i.e. HA rebooted or was upgraded and came back. Without this, the
 * Lovelace page sitting in the WebView keeps its dead websocket and every card
 * shows the "disconnected / unavailable" symbol until something forces a reload.
 *
 * Why the signal is reliable: this app is itself an ESPHome device that HA
 * connects to on port 6053. When HA restarts, that connection drops and
 * reconnects, and a reconnect re-sends SubscribeStatesRequest, which
 * EntityManager turns into [onClientConnected]. That fires exactly when HA is
 * provably back — far more robust than scraping HA's own websocket state from
 * injected JS. The WebView talks to HA over HTTP/ws on port 8123, a separate
 * channel, so reloading it can't feed back into the 6053 control connection.
 *
 * The FIRST connection seen by a freshly-(re)started server is ignored: the
 * WebView already loaded a fresh page at launch, and a server restart
 * (capability toggle, camera-res change) doesn't break the WebView's websocket,
 * so reloading then would be wasteful. Because [setupServer] builds a new
 * instance each time, [hasConnected] resets per server start for free — only a
 * reconnect while THIS server kept running (= HA, not us, restarted) reloads.
 */
class DashboardReloader : FeatureModule {
    override val name = "DashboardReloader"
    private val tag = "DashboardReloader"

    // Instance-scoped on purpose: a new DashboardReloader per setupServer() call
    // means the first connect after any app/server (re)start is treated as
    // "first" (no reload), while a reconnect to a still-running server is a real
    // HA restart (reload).
    private var hasConnected = false

    override fun handleMessage(msg: MessageLite): List<MessageLite> = emptyList()

    override fun onClientConnected() {
        if (!hasConnected) {
            hasConnected = true
            Log.i(tag, "HA connected (first for this server) — no dashboard reload")
            return
        }
        Log.i(tag, "HA reconnected — requesting dashboard reload")
        _reloadRequests.tryEmit(Unit)
    }

    companion object {
        // replay=0 so a collector re-attaching (e.g. config screen closes) does
        // NOT replay a stale reload. extraBufferCapacity=1 + DROP_OLDEST so a
        // reconnect that lands while the collector is mid-settle-delay isn't lost.
        private val _reloadRequests = MutableSharedFlow<Unit>(
            replay = 0,
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        /** Activity collects this and reloads the WebView after [RELOAD_SETTLE_MS]. */
        val reloadRequests: SharedFlow<Unit> = _reloadRequests

        /**
         * Grace period before reloading. onClientConnected fires late in HA's
         * boot (after core + the ESPHome integration load), so the frontend on
         * :8123 is almost always ready; this delay just absorbs the last sliver.
         */
        const val RELOAD_SETTLE_MS = 5_000L
    }
}
