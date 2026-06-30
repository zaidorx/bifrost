package com.kai.esphome.feature.lightsync

import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.data.ConfigStore
import com.kai.esphome.data.DeviceConfig
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.feature.sendspin.AudioSpectrum
import com.kai.esphome.proto.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Syncs music-reactive lighting to WLED matrices and WiZ smart bulbs using the
 * same [AudioSpectrum] FFT data that drives the on-screen visualizer.
 *
 * ## Architecture
 *
 * ```
 * AudioSpectrum.snapshot() ──┐
 *                            ├── LightSyncModule ──┬── WledMatrixController (DNRGB UDP :21324)
 * NowPlaying.metadata ───────┘                     └── WizController (JSON UDP :38899)
 * ```
 *
 * Two independent frame loops:
 * - **WLED**: configurable FPS (5-30, default 20) → full 32×32 frame via DNRGB
 * - **WiZ**:  ~5 fps → single derived colour sent to all configured bulbs
 *
 * ## ESPHome entities (keys 900-906)
 *
 * | Key | Type     | Object ID            | Purpose                        |
 * |-----|----------|----------------------|--------------------------------|
 * | 900 | Switch   | light_sync           | Master toggle                  |
 * | 901 | Select   | light_sync_mode      | Off/Spectrum/Ambient/BeatFlash |
 * | 902 | Number   | light_sync_brightness| 0-100 overall brightness        |
 * | 903 | Number   | light_sync_fps       | 5-30 frame rate                 |
 * | 904 | Text     | wled_matrix_ip       | WLED device IP address          |
 * | 905 | Text     | wiz_bulb_ips         | Comma-separated WiZ bulb IPs    |
 * | 906 | Button   | wiz_discover         | Scan LAN for WiZ bulbs          |
 */
class LightSyncModule(
    private val context: android.content.Context,
    private val configStore: ConfigStore,
    private val persistScope: CoroutineScope,
    initial: DeviceConfig,
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "LightSync"
    private val tag = "LightSync"

    // ---- Entity keys ----
    private val KEY_ENABLED = 900
    private val KEY_MODE = 901
    private val KEY_BRIGHTNESS = 902
    private val KEY_FPS = 903
    private val KEY_WLED_IP = 904
    private val KEY_WIZ_IPS = 905
    private val KEY_WIZ_DISCOVER = 906

    // ---- Observable state (seeded from persisted config) ----
    private val _enabled = MutableStateFlow(initial.lightSyncEnabled)
    val enabled: StateFlow<Boolean> = _enabled

    private val _mode = MutableStateFlow(initial.lightSyncMode)
    val mode: StateFlow<String> = _mode

    private val _brightness = MutableStateFlow(initial.lightSyncBrightness)
    val brightness: StateFlow<Int> = _brightness

    private val _fps = MutableStateFlow(initial.lightSyncFps)
    val fps: StateFlow<Int> = _fps

    private val _wledIp = MutableStateFlow(initial.wledMatrixIp)
    val wledIp: StateFlow<String> = _wledIp

    private val _wizIps = MutableStateFlow(initial.wizBulbIps)
    val wizIps: StateFlow<String> = _wizIps

    // ---- Controllers ----
    private val wled = WledMatrixController()
    private val wiz = WizController()

    // ---- Frame loop ----
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var frameJob: Job? = null

    init {
        // One-time migration: earlier builds stored the device IPs in Android
        // system settings (adb-set). If ConfigStore is still blank but a system
        // setting exists, adopt it and persist to ConfigStore so the values
        // aren't lost on this upgrade. Harmless once ConfigStore is populated.
        if (_wledIp.value.isBlank()) {
            migrateSystemSetting("wled_matrix_ip")?.let { _wledIp.value = it }
        }
        if (_wizIps.value.isBlank()) {
            migrateSystemSetting("wiz_bulb_ips")?.let { _wizIps.value = it }
        }
        if (_wledIp.value.isNotBlank() || _wizIps.value.isNotBlank()) {
            persist()
        }

        // Restore the running state: if light sync was on when the app last
        // stopped, resume the frame loop and reconnect to the WLED device.
        if (_enabled.value) {
            startFrameLoop()
            connectDevices()
        }
    }

    /** Read a legacy value from Android system settings, or null if absent. */
    private fun migrateSystemSetting(key: String): String? = try {
        android.provider.Settings.Global.getString(context.contentResolver, key)
            ?.takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }

    /**
     * Persist the current state slice to DataStore. Re-reads the latest config
     * first (other modules may have written between calls), copies in our
     * fields, and writes back — the same non-clobbering pattern as the other
     * persisted modules (e.g. IdleWatcherSwitch).
     */
    private fun persist() {
        persistScope.launch {
            val cur = configStore.config.first()
            configStore.update(
                cur.copy(
                    lightSyncEnabled = _enabled.value,
                    lightSyncMode = _mode.value,
                    lightSyncBrightness = _brightness.value,
                    lightSyncFps = _fps.value,
                    wledMatrixIp = _wledIp.value,
                    wizBulbIps = _wizIps.value,
                )
            )
        }
    }

    // ---- Rolling beat detection state ----
    private var rollingEnergy = 0.15f
    private val energyAlpha = 0.3f   // EMA smooth factor
    private val peakThreshold = 1.5f // multiplier over rolling avg to trigger peak

    // ---- WiZ colour smoothing ----
    // Smooth the dominant-band hue so it glides rather than strobing between
    // unrelated colours frame-to-frame, but still tracks the music.
    private var wizHue = 0f          // current smoothed hue [0,1)
    private var wizBeatGlow = 0f     // decaying beat brightness boost

    // ---- Frame pixel buffer (reused) ----
    private val pixels = IntArray(MatrixRenderer.PIXELS)

    // ---- Discovered WiZ bulbs cache ----
    data class WizBulb(val ip: String, val mac: String)
    private var discoveredBulbs: List<WizBulb> = emptyList()

    // ======================================================================
    // FeatureModule
    // ======================================================================

    override fun getEntities(): List<MessageLite> = listOf(
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("light_sync")
            .setKey(KEY_ENABLED)
            .setName("Light Sync")
            .setIcon("mdi:lightbulb-multiple")
            .build(),
        Api.ListEntitiesSelectResponse.newBuilder()
            .setObjectId("light_sync_mode")
            .setKey(KEY_MODE)
            .setName("Light Sync Mode")
            .setIcon("mdi:palette")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .addAllOptions(MatrixRenderer.ALL_MODES)
            .build(),
        // Brightness 0-100
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("light_sync_brightness")
            .setKey(KEY_BRIGHTNESS)
            .setName("Light Sync Brightness")
            .setIcon("mdi:brightness-6")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(0f).setMaxValue(100f).setStep(1f)
            .setMode(Api.NumberMode.NUMBER_MODE_SLIDER)
            .build(),
        // FPS 5-30
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("light_sync_fps")
            .setKey(KEY_FPS)
            .setName("Light Sync FPS")
            .setIcon("mdi:play-speed")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(5f).setMaxValue(30f).setStep(1f)
            .setMode(Api.NumberMode.NUMBER_MODE_BOX)
            .build(),
        // WLED matrix IP — no entity category so HA shows it in main controls.
        // minLength=0: a non-zero minimum makes HA mark an empty value invalid
        // and disable the input box, so it can never be filled in the first time.
        Api.ListEntitiesTextResponse.newBuilder()
            .setObjectId("wled_matrix_ip")
            .setKey(KEY_WLED_IP)
            .setName("WLED Matrix IP")
            .setIcon("mdi:led-strip")
            .setMinLength(0).setMaxLength(15)
            .setMode(Api.TextMode.TEXT_MODE_TEXT)
            .build(),
        // WiZ bulbs (comma-separated IPs) — no entity category
        Api.ListEntitiesTextResponse.newBuilder()
            .setObjectId("wiz_bulb_ips")
            .setKey(KEY_WIZ_IPS)
            .setName("WiZ Bulb IPs")
            .setIcon("mdi:lightbulb")
            .setMinLength(0).setMaxLength(255)
            .setMode(Api.TextMode.TEXT_MODE_TEXT)
            .build(),
        // Discover WiZ bulbs button
        Api.ListEntitiesButtonResponse.newBuilder()
            .setObjectId("wiz_discover")
            .setKey(KEY_WIZ_DISCOVER)
            .setName("Discover WiZ Bulbs")
            .setIcon("mdi:magnify")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .build(),
    )

    override fun getStates(): List<MessageLite> = listOf(
        Api.SwitchStateResponse.newBuilder().setKey(KEY_ENABLED).setState(_enabled.value).build(),
        Api.SelectStateResponse.newBuilder().setKey(KEY_MODE).setState(_mode.value).build(),
        Api.NumberStateResponse.newBuilder().setKey(KEY_BRIGHTNESS).setState(_brightness.value.toFloat()).build(),
        Api.NumberStateResponse.newBuilder().setKey(KEY_FPS).setState(_fps.value.toFloat()).build(),
        Api.TextStateResponse.newBuilder().setKey(KEY_WLED_IP).setState(_wledIp.value).build(),
        Api.TextStateResponse.newBuilder().setKey(KEY_WIZ_IPS).setState(_wizIps.value).build(),
        // Buttons have no state
    )

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.SwitchCommandRequest -> handleSwitch(msg)
            is Api.SelectCommandRequest -> handleSelect(msg)
            is Api.NumberCommandRequest -> handleNumber(msg)
            is Api.TextCommandRequest -> handleText(msg)
            is Api.ButtonCommandRequest -> handleButton(msg)
            else -> emptyList()
        }
    }

    private fun handleSwitch(msg: Api.SwitchCommandRequest): List<MessageLite> {
        if (msg.key != KEY_ENABLED) return emptyList()
        _enabled.value = msg.state
        Log.i(tag, "Light sync ${if (msg.state) "ON" else "OFF"}")

        if (msg.state) {
            startFrameLoop()
            connectDevices()
        } else {
            stopFrameLoop()
            wled.exitRealtime()
        }
        persist()

        return listOf(
            Api.SwitchStateResponse.newBuilder().setKey(KEY_ENABLED).setState(_enabled.value).build()
        )
    }

    private fun handleSelect(msg: Api.SelectCommandRequest): List<MessageLite> {
        if (msg.key != KEY_MODE) return emptyList()
        val chosen = msg.state.trim()
        if (chosen in MatrixRenderer.ALL_MODES) {
            _mode.value = chosen
            Log.i(tag, "Light sync mode = $chosen")
            MatrixRenderer.reset()
            persist()
        }
        return listOf(
            Api.SelectStateResponse.newBuilder().setKey(KEY_MODE).setState(_mode.value).build()
        )
    }

    private fun handleNumber(msg: Api.NumberCommandRequest): List<MessageLite> {
        return when (msg.key) {
            KEY_BRIGHTNESS -> {
                val v = msg.state.toInt().coerceIn(0, 100)
                _brightness.value = v
                Log.i(tag, "Brightness = $v")
                persist()
                listOf(Api.NumberStateResponse.newBuilder().setKey(KEY_BRIGHTNESS).setState(v.toFloat()).build())
            }
            KEY_FPS -> {
                val v = msg.state.toInt().coerceIn(5, 30)
                _fps.value = v
                Log.i(tag, "FPS = $v")
                persist()
                listOf(Api.NumberStateResponse.newBuilder().setKey(KEY_FPS).setState(v.toFloat()).build())
            }
            else -> emptyList()
        }
    }

    private fun handleText(msg: Api.TextCommandRequest): List<MessageLite> {
        return when (msg.key) {
            KEY_WLED_IP -> {
                _wledIp.value = msg.state.trim()
                Log.i(tag, "WLED IP = ${_wledIp.value}")
                wled.connect(_wledIp.value)
                persist()
                listOf(Api.TextStateResponse.newBuilder().setKey(KEY_WLED_IP).setState(_wledIp.value).build())
            }
            KEY_WIZ_IPS -> {
                _wizIps.value = msg.state.trim()
                Log.i(tag, "WiZ IPs = ${_wizIps.value}")
                persist()
                listOf(Api.TextStateResponse.newBuilder().setKey(KEY_WIZ_IPS).setState(_wizIps.value).build())
            }
            else -> emptyList()
        }
    }

    private fun handleButton(msg: Api.ButtonCommandRequest): List<MessageLite> {
        if (msg.key != KEY_WIZ_DISCOVER) return emptyList()
        Log.i(tag, "Discover WiZ bulbs triggered")
        discoverWizBulbs()
        return emptyList()  // Button has no state response
    }

    override fun stop() {
        stopFrameLoop()
        wled.disconnect()
        wiz.close()
        scope.cancel()
    }

    // ======================================================================
    // Device connection
    // ======================================================================

    private fun connectDevices() {
        if (_wledIp.value.isNotBlank()) {
            wled.connect(_wledIp.value)
        }
    }

    /**
     * Scan the LAN for WiZ bulbs via UDP broadcast. Results are logged and
     * a suggested IP list is broadcast back to HA.
     */
    private fun discoverWizBulbs() {
        val found = mutableSetOf<String>()
        val listenPort = 38900
        val socket = DatagramSocket(listenPort).apply { soTimeout = 2000 }

        // Send discovery broadcast
        val req = """{"method":"registration","params":{"phoneMac":"000000000000","register":false,"phoneIp":"0.0.0.0"}}"""
        val reqBuf = req.toByteArray()
        try {
            val broadcastAddr = InetAddress.getByName("255.255.255.255")
            val sendSock = DatagramSocket()
            repeat(5) {
                sendSock.send(DatagramPacket(reqBuf, reqBuf.size, broadcastAddr, 38899))
                Thread.sleep(200)
            }
            sendSock.close()
        } catch (e: Exception) {
            Log.e(tag, "WiZ discovery send error: ${e.message}")
        }

        // Collect responses
        val recvBuf = ByteArray(1024)
        while (true) {
            try {
                val pkt = DatagramPacket(recvBuf, recvBuf.size)
                socket.receive(pkt)
                val ip = pkt.address.hostAddress ?: continue
                found.add(ip)
            } catch (_: java.net.SocketTimeoutException) {
                break
            } catch (_: Exception) {
                break
            }
        }
        socket.close()

        discoveredBulbs = found.map { WizBulb(it, "") }
        Log.i(tag, "Discovered ${discoveredBulbs.size} WiZ bulb(s): ${discoveredBulbs.joinToString { it.ip }}")

        // If none configured and we found some, auto-set the text entity
        if (_wizIps.value.isBlank() && discoveredBulbs.isNotEmpty()) {
            val ips = discoveredBulbs.joinToString(",") { it.ip }
            _wizIps.value = ips
            persist()
            broadcast(Api.TextStateResponse.newBuilder().setKey(KEY_WIZ_IPS).setState(ips).build())
        }
    }

    // ======================================================================
    // Frame loop
    // ======================================================================

    private fun startFrameLoop() {
        frameJob?.cancel()
        frameJob = scope.launch {
            val pixels = IntArray(MatrixRenderer.PIXELS)
            var frame = 0
            var wizCounter = 0

            while (isActive) {
                val currentMode = _mode.value
                val currentBright = _brightness.value / 100f
                val currentFps = _fps.value

                if (currentMode == MatrixRenderer.MODE_OFF || currentBright < 0.01f) {
                    wled.exitRealtime()
                    delay(500)
                    continue
                }

                // Read FFT data
                val bands = AudioSpectrum.snapshot(32)

                // Compute overall energy and beat detection
                val energy = if (bands.isEmpty()) 0f else {
                    bands.sum() / bands.size
                }
                rollingEnergy = rollingEnergy * (1f - energyAlpha) + energy * energyAlpha
                val peak = energy > rollingEnergy * peakThreshold && energy > 0.3f

                if (wled.isConnected) {
                    MatrixRenderer.render(
                        mode = currentMode,
                        bands = bands,
                        frame = frame,
                        energy = energy,
                        peak = peak,
                        bright = currentBright,
                        pixels = pixels,
                    )
                    wled.sendFrame(pixels)
                }

                // WiZ: every 2nd frame (~10 fps at 20 fps loop rate). WiZ bulbs
                // apply their own internal fade, so a faster send rate keeps the
                // colour gliding rather than stepping.
                if (_wizIps.value.isNotBlank() && wizCounter++ % 2 == 0) {
                    sendWizUpdate(bands, energy, peak, currentBright, frame)
                }

                frame++
                delay(1000L / currentFps)
            }
        }
        Log.i(tag, "Frame loop started at ${_fps.value} fps in ${_mode.value} mode")
    }

    private fun stopFrameLoop() {
        frameJob?.cancel()
        frameJob = null
    }

    /**
     * Derive a colour from the audio spectrum and send to all configured WiZ
     * bulbs.
     *
     * Strategy:
     *   - **Hue** tracks the *dominant* frequency band (the loudest band right
     *     now) mapped across the full colour wheel, plus a slow time rotation so
     *     sustained passages still drift. The bass/treble-balance approach used
     *     before barely moved because a song's spectral tilt is near-constant —
     *     the dominant band, by contrast, jumps with the melody and beat.
     *   - **Brightness** follows overall energy with a beat-driven glow boost.
     */
    private fun sendWizUpdate(bands: FloatArray, energy: Float, peak: Boolean, bright: Float, frame: Int) {
        val ips = _wizIps.value.takeIf { it.isNotBlank() }?.split(",")
            ?.map { it.trim() }?.filter { it.isNotBlank() } ?: return

        if (ips.isEmpty()) return

        val n = bands.size
        if (n == 0) return

        // Find the dominant (loudest) band and its energy.
        var peakBand = 0
        var peakMag = 0f
        var totalMag = 0f
        for (i in 0 until n) {
            val m = bands[i].coerceIn(0f, 1f)
            totalMag += m
            if (m > peakMag) { peakMag = m; peakBand = i }
        }

        // Target hue: dominant band across the full wheel + slow time rotation.
        // The log-spaced bands mean low notes sit near red, highs sweep through
        // the spectrum — and the dominant band hops as the music plays.
        val timeRot = (frame * 0.0015f) % 1f
        val targetHue = ((peakBand.toFloat() / n) + timeRot) % 1f

        // Smooth toward the target on the shortest path around the wheel so the
        // colour glides instead of strobing, but still clearly tracks the music.
        var delta = targetHue - wizHue
        if (delta > 0.5f) delta -= 1f
        if (delta < -0.5f) delta += 1f
        wizHue = (wizHue + delta * 0.25f + 1f) % 1f

        // Beat glow — decaying boost so kicks read as a brightness pop.
        if (peak) wizBeatGlow = 1f
        wizBeatGlow *= 0.7f

        val sat = 0.85f
        val baseVal = (0.15f + energy * 0.85f).coerceIn(0f, 1f)
        val val_ = (baseVal + wizBeatGlow * 0.3f).coerceIn(0f, 1f) * bright

        if (val_ < 0.02f) {
            if (energy < 0.01f) {
                ips.forEach { wiz.setColor(it, 0, 0, 0, 0) }
            }
            return
        }

        // HSV → RGB
        val h = wizHue - kotlin.math.floor(wizHue)
        val hi = (h * 6).toInt()
        val f = h * 6 - hi
        val p = val_ * (1 - sat)
        val q = val_ * (1 - f * sat)
        val t = val_ * (1 - (1 - f) * sat)
        val (r, g, b) = when (hi % 6) {
            0 -> Triple(val_, t, p)
            1 -> Triple(q, val_, p)
            2 -> Triple(p, val_, t)
            3 -> Triple(p, q, val_)
            4 -> Triple(t, p, val_)
            else -> Triple(val_, p, q)
        }

        val ri = (r * 255).toInt().coerceIn(0, 255)
        val gi = (g * 255).toInt().coerceIn(0, 255)
        val bi = (b * 255).toInt().coerceIn(0, 255)
        // WiZ dimming is perceptual; keep it high so colour stays vivid and let
        // the RGB values carry the energy modulation.
        val dim = (40 + val_ * 60).toInt().coerceIn(10, 100)

        ips.forEach { wiz.setColor(it, ri, gi, bi, dim) }
    }
}
