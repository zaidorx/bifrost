package com.kai.esphome.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "esphome_config")

class ConfigStore(private val context: Context) {

    private val tokenStore = TokenStore(context)

    private object Keys {
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val API_PORT = intPreferencesKey("api_port")
        val MJPEG_PORT = intPreferencesKey("mjpeg_port")
        val WEBRTC_PORT = intPreferencesKey("webrtc_port")
        val BLUETOOTH_MAC = stringPreferencesKey("bluetooth_mac")
        val BLE_ENABLED = booleanPreferencesKey("ble_enabled")
        val SENSORS_ENABLED = booleanPreferencesKey("sensors_enabled")
        val MEDIA_PLAYER_ENABLED = booleanPreferencesKey("media_player_enabled")
        val CAMERA_ENABLED = booleanPreferencesKey("camera_enabled")
        val VOICE_ASSISTANT_ENABLED = booleanPreferencesKey("voice_assistant_enabled")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val SENDSPIN_ENABLED = booleanPreferencesKey("sendspin_enabled")
        val WEBVIEW_ENABLED = booleanPreferencesKey("webview_enabled")
        val LAUNCHER_ENABLED = booleanPreferencesKey("launcher_enabled")
        val UPDATE_URL = stringPreferencesKey("update_url")
        val AUTO_UPDATE_ENABLED = booleanPreferencesKey("auto_update_enabled")
        val AUTO_START = booleanPreferencesKey("auto_start")
        val HA_URL = stringPreferencesKey("ha_url")
        val ROOM = stringPreferencesKey("room")
        val BATTERY_MGMT_ENABLED = booleanPreferencesKey("battery_mgmt_enabled")
        val CHARGER_SWITCH_ENTITY = stringPreferencesKey("charger_switch_entity")
        val BATTERY_CHARGE_MIN = intPreferencesKey("battery_charge_min")
        val BATTERY_CHARGE_MAX = intPreferencesKey("battery_charge_max")
        val SETUP_COMPLETE = booleanPreferencesKey("setup_complete")
        val CAMERA_RESOLUTION = stringPreferencesKey("camera_resolution")
        val CAMERA_ROTATION = stringPreferencesKey("camera_rotation")
        val AUTO_DIM_ENABLED = booleanPreferencesKey("auto_dim_enabled")
        val IDLE_WATCHER_ENABLED = booleanPreferencesKey("idle_watcher_enabled")
        val DAY_DIM_BRIGHTNESS = intPreferencesKey("day_dim_brightness")
        val NIGHT_DIM_BRIGHTNESS = intPreferencesKey("night_dim_brightness")
        val IDLE_TIMEOUT_MIN = intPreferencesKey("idle_timeout_min")
        val MOTION_SENSOR_ENTITY = stringPreferencesKey("motion_sensor_entity")
        val MOTION_GRACE_SEC = intPreferencesKey("motion_grace_sec")
        val DAY_START_HOUR = intPreferencesKey("day_start_hour")
        val NIGHT_START_HOUR = intPreferencesKey("night_start_hour")
        val IMMICH_URL = stringPreferencesKey("immich_url")
        val SLIDESHOW_ENABLED = booleanPreferencesKey("slideshow_enabled")
        val SLIDESHOW_ALBUM_ID = stringPreferencesKey("slideshow_album_id")
        val SLIDESHOW_INTERVAL_SEC = intPreferencesKey("slideshow_interval_sec")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val LIGHT_SYNC_ENABLED = booleanPreferencesKey("light_sync_enabled")
        val LIGHT_SYNC_MODE = stringPreferencesKey("light_sync_mode")
        val LIGHT_SYNC_BRIGHTNESS = intPreferencesKey("light_sync_brightness")
        val LIGHT_SYNC_FPS = intPreferencesKey("light_sync_fps")
        val WLED_MATRIX_IP = stringPreferencesKey("wled_matrix_ip")
        val WIZ_BULB_IPS = stringPreferencesKey("wiz_bulb_ips")
        val VISUALIZER_STYLE = stringPreferencesKey("visualizer_style")
        val VISUALIZER_SENSITIVITY = floatPreferencesKey("visualizer_sensitivity")
        val VISUALIZER_SPEED = floatPreferencesKey("visualizer_speed")
        val VISUALIZER_HUE_SHIFT = floatPreferencesKey("visualizer_hue_shift")
        val VISUALIZER_SCALE = floatPreferencesKey("visualizer_scale")
    }

    val config: Flow<DeviceConfig> = context.dataStore.data.map { prefs ->
        DeviceConfig(
            deviceName = prefs[Keys.DEVICE_NAME] ?: android.os.Build.MODEL.lowercase().replace(" ", "-"),
            apiPort = prefs[Keys.API_PORT] ?: 6053,
            mjpegPort = prefs[Keys.MJPEG_PORT] ?: 8554,
            webrtcPort = prefs[Keys.WEBRTC_PORT] ?: 8555,
            bluetoothMac = prefs[Keys.BLUETOOTH_MAC] ?: "",
            bleEnabled = prefs[Keys.BLE_ENABLED] ?: true,
            sensorsEnabled = prefs[Keys.SENSORS_ENABLED] ?: true,
            mediaPlayerEnabled = prefs[Keys.MEDIA_PLAYER_ENABLED] ?: true,
            cameraEnabled = prefs[Keys.CAMERA_ENABLED] ?: true,
            voiceAssistantEnabled = prefs[Keys.VOICE_ASSISTANT_ENABLED] ?: true,
            wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: false,
            sendspinEnabled = prefs[Keys.SENDSPIN_ENABLED] ?: true,
            webviewEnabled = prefs[Keys.WEBVIEW_ENABLED] ?: true,
            launcherEnabled = prefs[Keys.LAUNCHER_ENABLED] ?: false,
            updateUrl = prefs[Keys.UPDATE_URL] ?: DeviceConfig.DEFAULT_UPDATE_URL,
            autoUpdateEnabled = prefs[Keys.AUTO_UPDATE_ENABLED] ?: true,
            autoStart = prefs[Keys.AUTO_START] ?: true,
            haUrl = prefs[Keys.HA_URL] ?: "",
            haToken = tokenStore.haToken,
            room = prefs[Keys.ROOM] ?: "",
            batteryManagementEnabled = prefs[Keys.BATTERY_MGMT_ENABLED] ?: false,
            chargerSwitchEntity = prefs[Keys.CHARGER_SWITCH_ENTITY] ?: "",
            batteryChargeMin = prefs[Keys.BATTERY_CHARGE_MIN] ?: 40,
            batteryChargeMax = prefs[Keys.BATTERY_CHARGE_MAX] ?: 60,
            setupComplete = prefs[Keys.SETUP_COMPLETE] ?: false,
            cameraResolution = prefs[Keys.CAMERA_RESOLUTION] ?: "720p",
            cameraRotation = prefs[Keys.CAMERA_ROTATION] ?: "auto",
            autoDimEnabled = prefs[Keys.AUTO_DIM_ENABLED] ?: true,
            idleWatcherEnabled = prefs[Keys.IDLE_WATCHER_ENABLED] ?: true,
            dayDimBrightness = prefs[Keys.DAY_DIM_BRIGHTNESS] ?: 40,
            nightDimBrightness = prefs[Keys.NIGHT_DIM_BRIGHTNESS] ?: 4,
            idleTimeoutMin = prefs[Keys.IDLE_TIMEOUT_MIN] ?: 5,
            motionSensorEntity = prefs[Keys.MOTION_SENSOR_ENTITY] ?: "",
            motionGraceSec = prefs[Keys.MOTION_GRACE_SEC] ?: 60,
            dayStartHour = prefs[Keys.DAY_START_HOUR] ?: 6,
            nightStartHour = prefs[Keys.NIGHT_START_HOUR] ?: 18,
            immichUrl = prefs[Keys.IMMICH_URL] ?: "",
            immichApiKey = tokenStore.immichApiKey,
            slideshowEnabled = prefs[Keys.SLIDESHOW_ENABLED] ?: false,
            slideshowAlbumId = prefs[Keys.SLIDESHOW_ALBUM_ID] ?: "",
            slideshowIntervalSec = prefs[Keys.SLIDESHOW_INTERVAL_SEC] ?: 10,
            keepScreenOn = prefs[Keys.KEEP_SCREEN_ON] ?: true,
            lightSyncEnabled = prefs[Keys.LIGHT_SYNC_ENABLED] ?: false,
            lightSyncMode = prefs[Keys.LIGHT_SYNC_MODE] ?: "Spectrum",
            lightSyncBrightness = prefs[Keys.LIGHT_SYNC_BRIGHTNESS] ?: 100,
            lightSyncFps = prefs[Keys.LIGHT_SYNC_FPS] ?: 20,
            wledMatrixIp = prefs[Keys.WLED_MATRIX_IP] ?: "",
            wizBulbIps = prefs[Keys.WIZ_BULB_IPS] ?: "",
            visualizerStyle = prefs[Keys.VISUALIZER_STYLE] ?: "bars",
            visualizerSensitivity = prefs[Keys.VISUALIZER_SENSITIVITY] ?: 1.0f,
            visualizerSpeed = prefs[Keys.VISUALIZER_SPEED] ?: 1.0f,
            visualizerHueShift = prefs[Keys.VISUALIZER_HUE_SHIFT] ?: 0.0f,
            visualizerScale = prefs[Keys.VISUALIZER_SCALE] ?: 1.0f,
        )
    }

    suspend fun update(config: DeviceConfig) {
        tokenStore.haToken = config.haToken
        tokenStore.immichApiKey = config.immichApiKey
        context.dataStore.edit { prefs ->
            prefs[Keys.DEVICE_NAME] = config.deviceName
            prefs[Keys.API_PORT] = config.apiPort
            prefs[Keys.MJPEG_PORT] = config.mjpegPort
            prefs[Keys.WEBRTC_PORT] = config.webrtcPort
            prefs[Keys.BLUETOOTH_MAC] = config.bluetoothMac
            prefs[Keys.BLE_ENABLED] = config.bleEnabled
            prefs[Keys.SENSORS_ENABLED] = config.sensorsEnabled
            prefs[Keys.MEDIA_PLAYER_ENABLED] = config.mediaPlayerEnabled
            prefs[Keys.CAMERA_ENABLED] = config.cameraEnabled
            prefs[Keys.VOICE_ASSISTANT_ENABLED] = config.voiceAssistantEnabled
            prefs[Keys.WAKE_WORD_ENABLED] = config.wakeWordEnabled
            prefs[Keys.SENDSPIN_ENABLED] = config.sendspinEnabled
            prefs[Keys.WEBVIEW_ENABLED] = config.webviewEnabled
            prefs[Keys.LAUNCHER_ENABLED] = config.launcherEnabled
            prefs[Keys.UPDATE_URL] = config.updateUrl
            prefs[Keys.AUTO_UPDATE_ENABLED] = config.autoUpdateEnabled
            prefs[Keys.AUTO_START] = config.autoStart
            prefs[Keys.HA_URL] = config.haUrl
            prefs[Keys.ROOM] = config.room
            prefs[Keys.BATTERY_MGMT_ENABLED] = config.batteryManagementEnabled
            prefs[Keys.CHARGER_SWITCH_ENTITY] = config.chargerSwitchEntity
            prefs[Keys.BATTERY_CHARGE_MIN] = config.batteryChargeMin
            prefs[Keys.BATTERY_CHARGE_MAX] = config.batteryChargeMax
            prefs[Keys.SETUP_COMPLETE] = config.setupComplete
            prefs[Keys.CAMERA_RESOLUTION] = config.cameraResolution
            prefs[Keys.CAMERA_ROTATION] = config.cameraRotation
            prefs[Keys.AUTO_DIM_ENABLED] = config.autoDimEnabled
            prefs[Keys.IDLE_WATCHER_ENABLED] = config.idleWatcherEnabled
            prefs[Keys.DAY_DIM_BRIGHTNESS] = config.dayDimBrightness
            prefs[Keys.NIGHT_DIM_BRIGHTNESS] = config.nightDimBrightness
            prefs[Keys.IDLE_TIMEOUT_MIN] = config.idleTimeoutMin
            prefs[Keys.MOTION_SENSOR_ENTITY] = config.motionSensorEntity
            prefs[Keys.MOTION_GRACE_SEC] = config.motionGraceSec
            prefs[Keys.DAY_START_HOUR] = config.dayStartHour
            prefs[Keys.NIGHT_START_HOUR] = config.nightStartHour
            prefs[Keys.IMMICH_URL] = config.immichUrl
            prefs[Keys.SLIDESHOW_ENABLED] = config.slideshowEnabled
            prefs[Keys.SLIDESHOW_ALBUM_ID] = config.slideshowAlbumId
            prefs[Keys.SLIDESHOW_INTERVAL_SEC] = config.slideshowIntervalSec
            prefs[Keys.KEEP_SCREEN_ON] = config.keepScreenOn
            prefs[Keys.LIGHT_SYNC_ENABLED] = config.lightSyncEnabled
            prefs[Keys.LIGHT_SYNC_MODE] = config.lightSyncMode
            prefs[Keys.LIGHT_SYNC_BRIGHTNESS] = config.lightSyncBrightness
            prefs[Keys.LIGHT_SYNC_FPS] = config.lightSyncFps
            prefs[Keys.WLED_MATRIX_IP] = config.wledMatrixIp
            prefs[Keys.WIZ_BULB_IPS] = config.wizBulbIps
            prefs[Keys.VISUALIZER_STYLE] = config.visualizerStyle
            prefs[Keys.VISUALIZER_SENSITIVITY] = config.visualizerSensitivity
            prefs[Keys.VISUALIZER_SPEED] = config.visualizerSpeed
            prefs[Keys.VISUALIZER_HUE_SHIFT] = config.visualizerHueShift
            prefs[Keys.VISUALIZER_SCALE] = config.visualizerScale
        }
    }
}
