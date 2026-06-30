package com.kai.esphome.data

data class DeviceConfig(
    val deviceName: String = "android-esphome",
    val apiPort: Int = 6053,
    val mjpegPort: Int = 8554,
    val webrtcPort: Int = 8555,
    val bluetoothMac: String = "",
    // Capability toggles default OFF — opt in to what you need from Settings.
    // These expose hardware/network surfaces (Bluetooth proxy, sensors, audio,
    // camera, microphone) so a fresh install stays quiet until configured.
    val bleEnabled: Boolean = false,
    val sensorsEnabled: Boolean = false,
    val mediaPlayerEnabled: Boolean = false,
    val cameraEnabled: Boolean = false,
    val voiceAssistantEnabled: Boolean = false,
    // Network Wyoming wake-word path (openWakeWord on wyomingHost:wyomingPort).
    // Off by default: the canonical pipeline is wake-word-free ambient, and no
    // device runs a local Wyoming server, so leaving this on just hot-loops the
    // client against a dead 127.0.0.1:10400 (~3 reconnects/sec). Flip on only
    // for a device that actually has a reachable wake server.
    val wakeWordEnabled: Boolean = false,
    val sendspinEnabled: Boolean = false,
    val webviewEnabled: Boolean = true,
    // When true, registers the HomeLauncherAlias as a HOME activity so the
    // device can boot directly into the kiosk UI. Toggled via HA from
    // LauncherModeSwitch. Default false → app behaves as a normal app and
    // the system's existing launcher stays in charge.
    val launcherEnabled: Boolean = false,
    val autoStart: Boolean = true,
    // Self-update: poll this endpoint for a newer build and install it.
    // Empty (the default) disables the updater entirely — set a URL only if you
    // self-host the latest.json feed. See feature/update/UpdateChecker.kt.
    val updateUrl: String = DEFAULT_UPDATE_URL,
    val autoUpdateEnabled: Boolean = false,
    // Physical room — used by voice-hub's room-aware coalescer to pick
    // the closest mic when two satellites in the same room both capture
    // the same utterance. Match Muninn's [[devices]].room. "varies" for
    // mobile devices (phone in pocket). Empty → legacy transcript-keyed
    // coalesce. See SATELLITE_ROOM_RMS_HANDOUT.md.
    val room: String = "",
    // Home Assistant API
    val haUrl: String = "",
    val haToken: String = "",              // long-lived access token
    // Battery management
    val batteryManagementEnabled: Boolean = false,
    val chargerSwitchEntity: String = "",  // e.g. "switch.pixel_charger"
    val batteryChargeMin: Int = 40,        // start charging below this
    val batteryChargeMax: Int = 60,        // stop charging above this
    // Kiosk mode
    val setupComplete: Boolean = false,
    // Camera resolution ("480p" | "720p" | "1080p"). Read by CameraEntity at start time.
    val cameraResolution: String = "720p",
    // Camera rotation override — static, per-mount setting.
    // "auto" (no rotation) | "0" | "90" | "180" | "270". See CameraRotationSelect.
    val cameraRotation: String = "auto",
    // Auto-dim
    val autoDimEnabled: Boolean = true,
    // Idle-watcher (inactivity → dream clock) gate. HA toggles this for
    // day/presence/cabinet-LED suppression; persisted so an app restart
    // (reboot or self-update) doesn't revert to "clock allowed" until HA's
    // next edge fires.
    val idleWatcherEnabled: Boolean = true,
    val dayDimBrightness: Int = 40,       // daytime dim level, 1-100 percent
    val nightDimBrightness: Int = 4,      // nighttime dim level, 1-100 percent
    val idleTimeoutMin: Int = 5,          // 1-30 minutes
    val motionSensorEntity: String = "",
    val motionGraceSec: Int = 60,         // seconds after motion clears before dim
    val dayStartHour: Int = 6,            // hour when daytime starts (0-23, fallback)
    val nightStartHour: Int = 18,         // hour when nighttime starts (0-23, fallback)
    // Immich photo slideshow — an alternative idle screen saver to the dream
    // clock. immichUrl + immichApiKey are device-local secrets (set in the
    // settings screen, key stored encrypted in TokenStore). slideshowEnabled /
    // AlbumId / IntervalSec are exposed as ESPHome entities so HA automations
    // drive the "certain days" policy. When slideshowEnabled is on AND Immich
    // is configured, the idle watcher shows photos instead of the clock.
    val immichUrl: String = "",            // e.g. http://immich.local:2283
    val immichApiKey: String = "",         // loaded from TokenStore
    val slideshowEnabled: Boolean = false, // HA "certain days" gate
    val slideshowAlbumId: String = "",     // Immich album UUID
    val slideshowIntervalSec: Int = 10,    // seconds per photo
    // When true, keeps the screen dimly on so Android 12+ doesn't suspend BLE
    // scanning. On TVs this fights the power button (ACQUIRE_CAUSES_WAKEUP
    // re-lights the display after shutdown), so toggle it OFF for TV installs.
    val keepScreenOn: Boolean = true,
    // Music-reactive light sync (WLED matrix + WiZ bulbs). All exposed as
    // ESPHome entities and persisted so an app restart / self-update restores
    // the last-commanded state (esp. the device IPs, which are tedious to
    // re-enter). See feature/lightsync/LightSyncModule.kt.
    val lightSyncEnabled: Boolean = false,
    val lightSyncMode: String = "Spectrum",      // see MatrixRenderer.ALL_MODES
    val lightSyncBrightness: Int = 100,          // 0-100
    val lightSyncFps: Int = 20,                  // 5-30
    val wledMatrixIp: String = "",               // WLED device IP
    val wizBulbIps: String = "",                 // comma-separated WiZ bulb IPs
    // On-screen music visualizer style + tuning. The fullscreen on/off switch
    // is deliberately NOT persisted (so a device doesn't boot into a fullscreen
    // takeover); only the look + dial-in settings survive a restart.
    val visualizerStyle: String = "bars",        // see VisualizerEntity.STYLES
    val visualizerSensitivity: Float = 1.0f,     // 0-2
    val visualizerSpeed: Float = 1.0f,           // 0-2
    val visualizerHueShift: Float = 0.0f,        // 0-360
    val visualizerScale: Float = 1.0f,           // 0.5-2
) {
    companion object {
        // Self-update feed endpoint. Empty by default → updater disabled. Set
        // this (per device via ConfigStore, or here for your own build) to a
        // host serving latest.json if you self-host updates.
        const val DEFAULT_UPDATE_URL = ""
    }
}
