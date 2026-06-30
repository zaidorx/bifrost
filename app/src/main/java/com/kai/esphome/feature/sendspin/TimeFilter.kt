package com.kai.esphome.feature.sendspin

/**
 * Two-dimensional Kalman filter tracking clock offset and drift between
 * this client and the SendSpin server. Uses the NTP-style four-timestamp
 * exchange from client/time ↔ server/time messages.
 *
 * State vector: [offset_µs, drift_µs_per_µs]
 * Measurement: one-way delay estimate from the four-timestamp exchange.
 */
class TimeFilter {

    // State: offset (µs) and drift (µs per µs)
    private var offset = 0.0
    private var drift = 0.0

    // Covariance matrix [2x2]
    private var p00 = 1e12  // variance of offset
    private var p01 = 0.0
    private var p10 = 0.0
    private var p11 = 1e6   // variance of drift

    // Process noise
    private val qOffset = 100.0     // µs² per update
    private val qDrift = 0.01       // (µs/µs)² per update

    // Measurement noise (network jitter)
    private var r = 1e6  // adapts over time

    private var lastUpdateUs = 0L
    var sampleCount = 0
        private set
    private var initialized = false

    /** Standard deviation of the offset estimate, in microseconds. */
    val stdErrUs: Double
        get() = if (initialized) kotlin.math.sqrt(p00) else Double.MAX_VALUE

    /**
     * Process a server/time response containing the four NTP-style timestamps.
     *
     * @param clientTx  client timestamp when client/time was sent (µs, local clock)
     * @param serverRx  server timestamp when it received our message (µs, server clock)
     * @param serverTx  server timestamp when it sent the response (µs, server clock)
     * @param clientRx  client timestamp when we received the response (µs, local clock)
     */
    fun update(clientTx: Long, serverRx: Long, serverTx: Long, clientRx: Long) {
        val rtt = (clientRx - clientTx) - (serverTx - serverRx)
        if (rtt < 0) return // invalid, skip

        // One-way delay estimate: offset = server_time - client_time
        // Using the classic NTP formula: offset = ((serverRx - clientTx) + (serverTx - clientRx)) / 2
        val measuredOffset = ((serverRx - clientTx).toDouble() + (serverTx - clientRx).toDouble()) / 2.0

        if (!initialized) {
            offset = measuredOffset
            drift = 0.0
            lastUpdateUs = clientRx
            initialized = true
            sampleCount = 1
            return
        }

        val dt = (clientRx - lastUpdateUs).toDouble()
        lastUpdateUs = clientRx
        sampleCount++

        // Predict step: propagate state with drift
        offset += drift * dt

        // Propagate covariance: P = F*P*F' + Q
        // F = [[1, dt], [0, 1]]
        val newP00 = p00 + dt * (p10 + p01) + dt * dt * p11 + qOffset
        val newP01 = p01 + dt * p11
        val newP10 = p10 + dt * p11
        val newP11 = p11 + qDrift
        p00 = newP00; p01 = newP01; p10 = newP10; p11 = newP11

        // Adapt measurement noise based on RTT (higher RTT = more jitter)
        val rttNoise = (rtt.toDouble() / 2.0).let { it * it }
        r = r * 0.9 + rttNoise * 0.1  // exponential moving average

        // Update step: H = [1, 0]
        val innovation = measuredOffset - offset
        val s = p00 + r  // innovation covariance
        val k0 = p00 / s  // Kalman gain for offset
        val k1 = p10 / s  // Kalman gain for drift

        offset += k0 * innovation
        drift += k1 * innovation

        // Update covariance: P = (I - K*H) * P
        val newP00u = (1 - k0) * p00
        val newP01u = (1 - k0) * p01
        val newP10u = -k1 * p00 + p10
        val newP11u = -k1 * p01 + p11
        p00 = newP00u; p01 = newP01u; p10 = newP10u; p11 = newP11u
    }

    /**
     * Convert a server timestamp to local client time.
     * server_time = client_time + offset  →  client_time = server_time - offset
     */
    fun serverToClientTime(serverTimeUs: Long): Long {
        if (!initialized) return serverTimeUs
        val now = System.nanoTime() / 1000
        val dt = (now - lastUpdateUs).toDouble()
        val currentOffset = offset + drift * dt
        return (serverTimeUs - currentOffset).toLong()
    }

    /**
     * Get the current client timestamp in microseconds (monotonic).
     */
    fun clientTimeUs(): Long = System.nanoTime() / 1000

    /**
     * Whether the filter has converged enough for synchronized playback.
     *
     * The Kalman filter's adaptive measurement-noise estimate doesn't
     * stabilize in the first handful of samples, so early estimates can
     * still walk by seconds even while reported variance looks low.
     * Gating on both sample count AND stdErr catches the "variance low but
     * offset still moving" window at a cost of ~2 s of extra wait at stream
     * start.
     *
     * 50 ms threshold chosen empirically: steady-state stdErr sits around
     * 7-12 ms, but it spikes to 30+ ms during WS reconnects and after
     * pause/resume gaps when RTT jitter inflates the adaptive measurement
     * noise. 5 ms was unreachable; 15 ms was hit-or-miss on resume;
     * 50 ms covers the transient spikes. Even at 50 ms stdErr, the expected
     * offset-estimate error is still tight enough for LAN group sync —
     * dominant contributor to the LVA-Pixel offset is audio-pipeline
     * latency, not clock drift. Filter tuning (p11 init = 1e6, qDrift)
     * could give sub-ms stdErr and make this threshold irrelevant, but
     * that's a bigger change for later.
     */
    val isSynchronized: Boolean
        get() = initialized && sampleCount >= 10 && stdErrUs <= 50_000.0

    fun reset() {
        offset = 0.0; drift = 0.0
        p00 = 1e12; p01 = 0.0; p10 = 0.0; p11 = 1e6
        lastUpdateUs = 0L; sampleCount = 0; initialized = false
    }
}
