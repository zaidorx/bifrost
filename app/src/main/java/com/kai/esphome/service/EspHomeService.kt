package com.kai.esphome.service

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.protobuf.MessageLite
import com.kai.esphome.EspHomeApp
import com.kai.esphome.MainActivity
import com.kai.esphome.data.ConfigStore
import com.kai.esphome.data.DeviceConfig
import com.kai.esphome.feature.EntityManager
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.feature.battery.BatteryManager as BatteryChargingManager
import com.kai.esphome.feature.ble.BleProxy
import com.kai.esphome.feature.capability.CapabilitySwitch
import com.kai.esphome.feature.camera.CameraEntity
import com.kai.esphome.feature.media.MediaPlayerEntity
import com.kai.esphome.feature.screen.DashboardReloader
import com.kai.esphome.feature.screen.DreamClockSwitch
import com.kai.esphome.feature.screen.IdleWatcherSwitch
import com.kai.esphome.feature.screen.LauncherModeSwitch
import com.kai.esphome.feature.screen.MotionAwareAutoDim
import com.kai.esphome.feature.screen.LaunchAppButton
import com.kai.esphome.feature.screen.ScreenBrightnessEntity
import com.kai.esphome.feature.screen.SlideshowEntity
import com.kai.esphome.feature.lightsync.LightSyncModule
import com.kai.esphome.feature.screen.VisualizerEntity
import com.kai.esphome.feature.sensor.SensorManager
import com.kai.esphome.feature.voice.VoiceAssistantEntity
import com.kai.esphome.protocol.ApiServer
import com.kai.esphome.protocol.MdnsPublisher
import com.kai.esphome.protocol.MessageRouter
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

class EspHomeService : Service() {

    private val tag = "EspHomeService"
    // SupervisorJob keeps a failing child from cancelling siblings, but it does
    // NOT swallow the exception — without a handler an uncaught throwable in any
    // scope.launch{} (e.g. a stray runtime exception in the API read loop) would
    // reach the thread's default handler and crash the process. Log it instead.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main +
            CoroutineExceptionHandler { _, e -> Log.e(tag, "Uncaught exception in service scope", e) }
    )

    private var apiServer: ApiServer? = null
    private var mdnsPublisher: MdnsPublisher? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val features = mutableListOf<FeatureModule>()
    private var voiceAssistant: VoiceAssistantEntity? = null
    @Volatile private var serverStarting = false
    private var keepScreenOn = false
    private var screenReceiver: android.content.BroadcastReceiver? = null
    private var originalScreenTimeout = 600000 // default 10 min, saved on start

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundWithNotification()

        // Skip if server is already running or starting (e.g. Activity recreated on rotation)
        if (apiServer != null || serverStarting) {
            Log.d(tag, "Server already running/starting, skipping restart")
            return START_STICKY
        }
        serverStarting = true

        scope.launch {
            val config = ConfigStore(this@EspHomeService).config.first()
            disableScreenTimeout()
            // Keep screen dimly on for BLE scanning (Android 12+ suspends scans
            // with screen off). Toggle via Keep Screen On in HA — TVs should
            // disable this or the wake lock fights the power button.
            acquireWakeLock(keepScreenOn = config.keepScreenOn)
            setupServer(config)
        }

        return START_STICKY
    }

    private fun stopServer() {
        features.forEach { it.stop() }
        features.clear()
        voiceAssistant = null
        apiServer?.stop()
        apiServer = null
        serverStarting = false
        mdnsPublisher?.unregister()
        mdnsPublisher = null
    }

    /** Tear down and re-init the server — invoked by CapabilitySwitch toggles. */
    private fun restartServer() {
        Log.i(tag, "Restarting server (capability toggled)")
        scope.launch {
            stopServer()
            val config = ConfigStore(this@EspHomeService).config.first()
            serverStarting = true
            setupServer(config)
        }
    }

    private fun startForegroundWithNotification() {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, EspHomeApp.CHANNEL_ID)
            .setContentTitle("Bifrost")
            .setContentText("Running as ESPHome device")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            // SDK 29+ supports foreground service types
            val allTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            val withoutMic = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            val baseTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK

            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, allTypes)
            } catch (_: Exception) {
                try {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, withoutMic)
                } catch (_: Exception) {
                    try {
                        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, baseTypes)
                    } catch (_: Exception) {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                }
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun disableScreenTimeout() {
        try {
            originalScreenTimeout = android.provider.Settings.System.getInt(
                contentResolver,
                android.provider.Settings.System.SCREEN_OFF_TIMEOUT,
                600000
            )
            android.provider.Settings.System.putInt(
                contentResolver,
                android.provider.Settings.System.SCREEN_OFF_TIMEOUT,
                Int.MAX_VALUE
            )
            Log.i(tag, "Screen timeout disabled (was ${originalScreenTimeout}ms)")
        } catch (e: Exception) {
            Log.w(tag, "Could not disable screen timeout: ${e.message}")
        }
    }

    private fun restoreScreenTimeout() {
        try {
            android.provider.Settings.System.putInt(
                contentResolver,
                android.provider.Settings.System.SCREEN_OFF_TIMEOUT,
                originalScreenTimeout
            )
            Log.i(tag, "Screen timeout restored to ${originalScreenTimeout}ms")
        } catch (e: Exception) {
            Log.w(tag, "Could not restore screen timeout: ${e.message}")
        }
    }

    private fun acquireWakeLock(keepScreenOn: Boolean) {
        this.keepScreenOn = keepScreenOn
        val pm = getSystemService(POWER_SERVICE) as PowerManager

        if (keepScreenOn) {
            // Keep screen dimly on so Android doesn't suspend BLE scans.
            @Suppress("DEPRECATION")
            wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK,
                "esphome-android::service"
            ).apply { acquire() }

            // Force manual brightness at the absolute minimum Android allows.
            try {
                android.provider.Settings.System.putInt(
                    contentResolver,
                    android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
                    0  // manual
                )
                android.provider.Settings.System.putInt(
                    contentResolver,
                    android.provider.Settings.System.SCREEN_BRIGHTNESS,
                    1  // minimum
                )
            } catch (e: Exception) {
                Log.w(tag, "Could not set brightness: ${e.message}")
            }
        } else {
            // Partial wake lock keeps the process alive without affecting the
            // display — appropriate for TVs (no BLE-screen-on requirement) and
            // for non-BLE phone setups.
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "esphome-android::service"
            ).apply { acquire() }
        }
    }

    // ESPHome entity-key allocation map — keys MUST be unique per device
    // across ALL entity types (the native API routes some clients by key
    // alone, so cross-type reuse races states; this bit us with a "5.0" Idle
    // Timeout colliding with the Update Status text sensor). Each module owns
    // a disjoint block; keep new modules clear of these:
    //   100-107 SensorManager     200      MediaPlayer      300-301 Camera
    //   400-403 BatteryManager    500      ScreenBrightness 501-502 DreamClock
    //   503     LaunchAppButton   504      IdleWatcher      505     LauncherMode
    //   509     AutoDimSwitch (legacy/unregistered)
    //   510     MicMuteSwitch     520-525,527 Slideshow      530-531  Visualizer
    //   600-608  MotionAwareAutoDim
    //   700-701 UpdateFeature     800-808  CapabilitySwitch  810-811 Camera res/rotation selects
    //   900-906 LightSyncModule (WLED matrix + WiZ bulbs)
    private suspend fun setupServer(config: DeviceConfig) {
        val featureModules = mutableListOf<FeatureModule>()
        var bleFeatureFlags = 0
        var bluetoothMac = ""

        // Broadcast callback — delegates to apiServer once it's initialized
        val broadcast: (MessageLite) -> Unit = { msg -> apiServer?.broadcastMessage(msg) }

        // BLE Proxy — start scanning immediately so it's active before HA subscribes
        if (config.bleEnabled) {
            val ble = BleProxy(this, broadcast, config.bluetoothMac)
            bleFeatureFlags = ble.featureFlags
            bluetoothMac = ble.bluetoothMac
            ble.startPreScanning()
            featureModules.add(ble)
        }

        // Sensors
        if (config.sensorsEnabled) {
            val sensors = SensorManager(this, broadcast)
            sensors.start()
            featureModules.add(sensors)
        }

        // Media Player (with optional SendSpin integration)
        var mediaPlayer: MediaPlayerEntity? = null
        if (config.mediaPlayerEnabled) {
            val media = MediaPlayerEntity(
                context = this,
                broadcast = broadcast,
                sendspinEnabled = config.sendspinEnabled,
                deviceName = config.deviceName,
            )
            media.start()
            mediaPlayer = media
            mediaPlayerEntity = media
            featureModules.add(media)
        }

        if (config.cameraEnabled) {
            try {
                val (cw, ch) = com.kai.esphome.feature.capability.CameraResolutionSelect
                    .dimensions(config.cameraResolution)
                val rot = com.kai.esphome.feature.capability.CameraRotationSelect
                    .override(config.cameraRotation)
                val camera = CameraEntity(
                    this, broadcast,
                    config.webrtcPort, config.mjpegPort, // mjpegPort reused as RTSP port
                    cw, ch,
                    rot,
                )
                camera.start()
                featureModules.add(camera)
            } catch (e: Exception) {
                Log.w(tag, "Camera disabled: ${e.message}")
            }
        }

        // Voice Assistant
        var vaFlags = 0
        if (config.voiceAssistantEnabled) {
            // Mic-mute switch (HA-controlled) registered alongside the VA
            // so VoiceAssistantEntity can observe its StateFlow and tear
            // down/restart AudioRecord on toggle.
            val micMute = com.kai.esphome.feature.voice.MicMuteSwitch(this, broadcast)
            featureModules.add(micMute)
            // Room source-of-truth lives in a process-wide singleton.
            // - Settings field is an explicit override.
            // - HaAreaStateImporter (below) subscribes to HA's
            //   `sensor.esphome_device_rooms.rooms` over the existing
            //   ESPHome native API connection — no HA token required.
            com.kai.esphome.feature.voice.RoomState.init(this)
            com.kai.esphome.feature.voice.RoomState.setOverride(config.room)
            featureModules.add(
                com.kai.esphome.feature.voice.HaAreaStateImporter(config.deviceName)
            )
            val va = VoiceAssistantEntity(
                this, broadcast, scope,
                wakeWordEnabled = config.wakeWordEnabled,
            )
            voiceAssistant = va
            vaFlags = VoiceAssistantEntity.featureFlags()
            featureModules.add(va)
        }

        // Screen brightness — always registered, controlled via HA light entity
        val screenBrightness = ScreenBrightnessEntity(this, broadcast)
        featureModules.add(screenBrightness)

        // Launch app button — brings Activity to foreground from HA
        val launchButton = LaunchAppButton(this)
        featureModules.add(launchButton)

        // Dream clock switch — always registered, toggles clock screen saver
        val dreamClock = DreamClockSwitch(broadcast)
        dreamClockSwitch = dreamClock
        featureModules.add(dreamClock)

        // Immich photo slideshow — the alternative idle screen saver. HA owns
        // the "certain days" gate + album + interval via ESPHome entities;
        // MainActivity renders the photos. Persisted so a restart restores
        // HA's last-commanded gate state.
        //
        // Pre-fetch the album list (for the album dropdown) before building the
        // module — ESPHome Select options are fixed at registration time. Bounded
        // so an unreachable Immich can't stall startup; empty list → the dropdown
        // shows a "set Immich URL + key" placeholder.
        val immichAlbums = if (config.immichUrl.isNotBlank() && config.immichApiKey.isNotBlank()) {
            kotlinx.coroutines.withTimeoutOrNull(6000) {
                com.kai.esphome.data.ImmichClient.fetchAlbums(config.immichUrl, config.immichApiKey)
            } ?: emptyList()
        } else emptyList()
        val slideshow = SlideshowEntity(
            configStore = ConfigStore(this),
            scope = scope,
            initial = config,
            broadcast = broadcast,
            albums = immichAlbums,
            restart = { restartServer() },
        )
        slideshowEntity = slideshow
        featureModules.add(slideshow)

        // SendSpin music visualizer — a fullscreen audio-reactive screen mode
        // (vendored, muted VoltViz in a WebView). HA owns the on/off switch +
        // viz style + dial-in URL; MainActivity renders it on top of the kiosk.
        val visualizer = VisualizerEntity(
            configStore = ConfigStore(this),
            persistScope = scope,
            initial = config,
            broadcast = broadcast,
        )
        visualizerEntity = visualizer
        featureModules.add(visualizer)

        // Music-reactive light sync — drives WLED matrix + WiZ bulbs from
        // AudioSpectrum FFT data. Keys 900-906. Always registered; HA switch
        // (light_sync) gates the frame loop. State (mode, brightness, fps, device
        // IPs, on/off) persisted via ConfigStore so it survives restarts.
        val lightSync = LightSyncModule(
            context = this,
            configStore = ConfigStore(this),
            persistScope = scope,
            initial = config,
            broadcast = broadcast,
        )
        lightSyncModule = lightSync
        featureModules.add(lightSync)

        // Dashboard auto-reload — when HA reconnects to this device (i.e. HA
        // rebooted/upgraded), reload the WebView so cards don't sit showing the
        // "disconnected" symbol. WebView-role devices only; headless has no page.
        if (config.webviewEnabled) {
            featureModules.add(DashboardReloader())
        }

        // Motion-aware auto-dim — idle timeout, configurable dim level,
        // and optional motion sensor integration (HA writes 0/1 to presence).
        val autoDim = MotionAwareAutoDim(this, broadcast, scope, config)
        featureModules.add(autoDim)

        // Per-device gate for the inactivity → dream-clock watcher.
        // Persisted so a restart/self-update doesn't revert it to "clock
        // allowed" until HA's next day/presence edge.
        val idleWatcher = IdleWatcherSwitch(
            configStore = ConfigStore(this),
            scope = scope,
            initial = config,
            broadcast = broadcast,
        )
        featureModules.add(idleWatcher)

        // Launcher mode — toggles the HomeLauncherAlias on/off so the device
        // can boot directly into the kiosk UI as a Home app.
        val launcherMode = LauncherModeSwitch(
            context = this,
            configStore = ConfigStore(this),
            scope = scope,
            initial = config,
            broadcast = broadcast,
        )
        featureModules.add(launcherMode)

        // Battery management — always registered, config managed via HA entities
        val batteryMgr = BatteryChargingManager(this, broadcast, scope, config)
        batteryMgr.start()
        featureModules.add(batteryMgr)

        // Self-update — "Check for Updates" button + "Update Status" sensor,
        // plus a background poll. Removes the need to push APKs over adb.
        val updater = com.kai.esphome.feature.update.UpdateFeature(
            context = this,
            updateUrl = config.updateUrl,
            autoCheck = config.autoUpdateEnabled,
            scope = scope,
            broadcast = broadcast,
        )
        updater.start()
        featureModules.add(updater)

        // Capability switches — expose each startup flag as an HA switch
        val capSwitch = CapabilitySwitch(
            configStore = ConfigStore(this),
            scope = scope,
            initial = config,
            restart = { restartServer() },
            broadcast = broadcast,
        )
        featureModules.add(capSwitch)

        // Camera resolution select — 480p / 720p / 1080p
        val camResSelect = com.kai.esphome.feature.capability.CameraResolutionSelect(
            configStore = ConfigStore(this),
            scope = scope,
            initial = config,
            restart = { restartServer() },
            broadcast = broadcast,
        )
        featureModules.add(camResSelect)

        // Camera rotation select — auto / 0 / 90 / 180 / 270 (per-mount static)
        val camRotSelect = com.kai.esphome.feature.capability.CameraRotationSelect(
            configStore = ConfigStore(this),
            scope = scope,
            initial = config,
            restart = { restartServer() },
            broadcast = broadcast,
        )
        featureModules.add(camRotSelect)

        // Entity manager handles DeviceInfo and ListEntities
        val macAddress = getWifiMacAddress()
        val entityManager = EntityManager(
            deviceName = config.deviceName,
            friendlyName = "Android ${android.os.Build.MODEL}",
            macAddress = macAddress,
            bluetoothMac = bluetoothMac,
            bleFeatureFlags = bleFeatureFlags,
            voiceAssistantFlags = vaFlags,
            features = featureModules,
        )

        // Build router: entity manager first (handles DeviceInfo/ListEntities),
        // then individual feature modules
        val allHandlers = mutableListOf<FeatureModule>(entityManager) + featureModules
        features.addAll(allHandlers)

        val router = MessageRouter(allHandlers)
        val server = ApiServer(
            port = config.apiPort,
            deviceName = config.deviceName,
            messageRouter = router,
            scope = scope,
        )
        apiServer = server
        server.start()

        // Push current screen brightness so HA slider is in sync immediately
        ScreenBrightnessEntity.syncState()

        // mDNS discovery
        val mdns = MdnsPublisher(this)
        mdnsPublisher = mdns
        mdns.register(config.deviceName, config.apiPort, macAddress)
        mediaPlayer?.sendspinPort?.let { port ->
            mdns.registerSendspin(config.deviceName, port)
        }

        Log.i(tag, "Server started: ${config.deviceName} on port ${config.apiPort}")
        Log.i(tag, "Features: BLE=${config.bleEnabled}, Sensors=${config.sensorsEnabled}, " +
                "Media=${config.mediaPlayerEnabled}, Camera=${config.cameraEnabled}, " +
                "VoiceAssistant=${config.voiceAssistantEnabled}, SendSpin=${config.sendspinEnabled}")
    }

    private fun getWifiMacAddress(): String {
        // Try real MAC from NetworkInterface
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.name != "wlan0") continue
                val mac = iface.hardwareAddress ?: continue
                val macStr = mac.joinToString(":") { "%02X".format(it) }
                if (macStr != "02:00:00:00:00:00") return macStr
            }
        } catch (_: Exception) {}
        // Generate stable MAC from ANDROID_ID (same approach as BLE, different seed)
        val androidId = android.provider.Settings.Secure.getString(
            contentResolver, android.provider.Settings.Secure.ANDROID_ID
        ) ?: "esphome-android-wifi"
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest("wifi-$androidId".toByteArray())
        val b0 = (hash[0].toInt() and 0xFC) or 0x02
        return "%02X:%02X:%02X:%02X:%02X:%02X".format(
            b0, hash[1].toInt() and 0xFF, hash[2].toInt() and 0xFF,
            hash[3].toInt() and 0xFF, hash[4].toInt() and 0xFF, hash[5].toInt() and 0xFF
        )
    }

    override fun onDestroy() {
        Log.i(tag, "Service destroying")
        stopServer()
        screenReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Exception) {}
        }
        screenReceiver = null
        wakeLock?.let { if (it.isHeld) it.release() }
        restoreScreenTimeout()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 1

        /** Reference for the Activity to dismiss the dream clock on tap. */
        var dreamClockSwitch: DreamClockSwitch? = null
            private set

        /** Reference for the Activity to activate/dismiss the photo slideshow. */
        var slideshowEntity: SlideshowEntity? = null
            private set

        /** Reference for the Activity to dismiss the visualizer on tap. */
        var visualizerEntity: VisualizerEntity? = null
            private set

        /** Reference for the Activity to dismiss the video overlay on tap. */
        var mediaPlayerEntity: MediaPlayerEntity? = null
            private set

        /** Light sync module for WLED matrix + WiZ bulbs. */
        var lightSyncModule: LightSyncModule? = null
            private set

        fun getLocalIpAddress(): String? {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (iface.isLoopback || !iface.isUp) continue
                    val addresses = iface.inetAddresses
                    while (addresses.hasMoreElements()) {
                        val addr = addresses.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            return addr.hostAddress
                        }
                    }
                }
            } catch (_: Exception) {}
            return null
        }
    }
}
