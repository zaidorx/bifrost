package com.kai.esphome.feature.sensor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager as AndroidSensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Exposes phone sensors as ESPHome sensor entities:
 * - Battery level (sensor, %)
 * - Charging state (binary_sensor)
 * - WiFi RSSI (sensor, dBm)
 * - Proximity (binary_sensor)
 * - Ambient light (sensor, lux)
 * - Barometric pressure (sensor, hPa)
 * - Screen state (binary_sensor)
 * - Ambient noise level (sensor, dB)
 */
class SensorManager(
    private val context: Context,
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "SensorManager"
    private val tag = "SensorManager"
    private val handler = Handler(Looper.getMainLooper())

    // Entity keys
    private val batteryLevelKey = 100
    private val chargingKey = 101
    private val wifiRssiKey = 102
    private val proximityKey = 103
    private val lightKey = 104
    private val pressureKey = 105
    private val screenStateKey = 106
    private val noiseKey = 107

    // State
    private var batteryLevel: Float = 0f
    private var isCharging: Boolean = false
    private var wifiRssi: Float = -100f
    private var isNear: Boolean = false
    private var lightLux: Float = 0f
    private var pressure: Float = 0f
    private var screenOn: Boolean = true
    private var noiseDb: Float = 0f
    private var started = false

    // Hardware sensor availability
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as AndroidSensorManager
    private val proximitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val pressureSensor = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    // Audio recording for noise level
    private var audioRecord: AudioRecord? = null
    private var noisePollRunning = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)

            batteryLevel = if (scale > 0) (level.toFloat() / scale.toFloat()) * 100f else 0f
            isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL

            broadcast(buildBatteryState())
            broadcast(buildChargingState())
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            screenOn = intent.action == Intent.ACTION_SCREEN_ON
            broadcast(buildScreenState())
        }
    }

    private val hwSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_PROXIMITY -> {
                    val maxRange = event.sensor.maximumRange
                    val newNear = event.values[0] < maxRange
                    if (newNear != isNear) {
                        isNear = newNear
                        broadcast(buildProximityState())
                    }
                }
                Sensor.TYPE_LIGHT -> {
                    val newLux = event.values[0]
                    if (kotlin.math.abs(newLux - lightLux) > 1f) {
                        lightLux = newLux
                        broadcast(buildLightState())
                    }
                }
                Sensor.TYPE_PRESSURE -> {
                    val newPressure = event.values[0]
                    if (kotlin.math.abs(newPressure - pressure) > 0.1f) {
                        pressure = newPressure
                        broadcast(buildPressureState())
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun start() {
        if (started) return
        started = true
        context.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

        // Screen state
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        context.registerReceiver(screenReceiver, screenFilter)

        // Hardware sensors
        proximitySensor?.let {
            sensorManager.registerListener(hwSensorListener, it, AndroidSensorManager.SENSOR_DELAY_NORMAL)
            Log.i(tag, "Proximity sensor registered")
        }
        lightSensor?.let {
            sensorManager.registerListener(hwSensorListener, it, AndroidSensorManager.SENSOR_DELAY_NORMAL)
            Log.i(tag, "Light sensor registered")
        }
        pressureSensor?.let {
            sensorManager.registerListener(hwSensorListener, it, AndroidSensorManager.SENSOR_DELAY_NORMAL)
            Log.i(tag, "Pressure sensor registered")
        }

        pollWifiRssi()
        startNoisePoll()
        Log.i(tag, "Sensors started")
    }

    private fun pollWifiRssi() {
        @Suppress("DEPRECATION")
        val rssi = (wifiManager.connectionInfo?.rssi ?: -100).toFloat()
        if (rssi != wifiRssi) {
            wifiRssi = rssi
            broadcast(buildWifiRssiState())
        }
        handler.postDelayed({ pollWifiRssi() }, 30_000)
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun startNoisePoll() {
        noisePollRunning = true
        Thread {
            val sampleRate = 8000
            val bufferSize = AudioRecord.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (bufferSize == AudioRecord.ERROR || bufferSize == AudioRecord.ERROR_BAD_VALUE) {
                Log.w(tag, "Cannot create AudioRecord for noise measurement")
                return@Thread
            }

            try {
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC, sampleRate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    Log.w(tag, "AudioRecord not initialized")
                    recorder.release()
                    return@Thread
                }
                audioRecord = recorder
                recorder.startRecording()

                val buffer = ShortArray(bufferSize / 2)
                while (noisePollRunning) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        var sum = 0.0
                        for (i in 0 until read) {
                            sum += buffer[i].toDouble() * buffer[i].toDouble()
                        }
                        val rms = sqrt(sum / read)
                        val db = if (rms > 0) (20 * log10(rms)).toFloat().coerceIn(0f, 120f) else 0f
                        if (kotlin.math.abs(db - noiseDb) > 1f) {
                            noiseDb = db
                            handler.post { broadcast(buildNoiseState()) }
                        }
                    }
                    Thread.sleep(5000) // poll every 5 seconds
                }

                recorder.stop()
                recorder.release()
            } catch (e: Exception) {
                Log.w(tag, "Noise measurement failed: ${e.message}")
            }
        }.apply {
            isDaemon = true
            name = "noise-meter"
            start()
        }
    }

    override fun handleMessage(msg: MessageLite): List<MessageLite> = emptyList()

    override fun getEntities(): List<MessageLite> {
        val entities = mutableListOf(
            buildBatteryLevelEntity(),
            buildChargingEntity(),
            buildWifiRssiEntity(),
            buildScreenStateEntity(),
            buildNoiseEntity(),
        )
        if (proximitySensor != null) entities.add(buildProximityEntity())
        if (lightSensor != null) entities.add(buildLightEntity())
        if (pressureSensor != null) entities.add(buildPressureEntity())
        return entities
    }

    override fun getStates(): List<MessageLite> {
        val states = mutableListOf(
            buildBatteryState(),
            buildChargingState(),
            buildWifiRssiState(),
            buildScreenState(),
            buildNoiseState(),
        )
        if (proximitySensor != null) states.add(buildProximityState())
        if (lightSensor != null) states.add(buildLightState())
        if (pressureSensor != null) states.add(buildPressureState())
        return states
    }

    // --- Entity definitions ---

    private fun buildBatteryLevelEntity(): Api.ListEntitiesSensorResponse =
        Api.ListEntitiesSensorResponse.newBuilder()
            .setObjectId("battery_level")
            .setKey(batteryLevelKey)
            .setName("Battery Level")
            .setIcon("mdi:battery")
            .setUnitOfMeasurement("%")
            .setAccuracyDecimals(0)
            .setDeviceClass("battery")
            .setStateClass(Api.SensorStateClass.STATE_CLASS_MEASUREMENT)
            .build()

    private fun buildChargingEntity(): Api.ListEntitiesBinarySensorResponse =
        Api.ListEntitiesBinarySensorResponse.newBuilder()
            .setObjectId("charging")
            .setKey(chargingKey)
            .setName("Charging")
            .setIcon("mdi:battery-charging")
            .setDeviceClass("battery_charging")
            .build()

    private fun buildWifiRssiEntity(): Api.ListEntitiesSensorResponse =
        Api.ListEntitiesSensorResponse.newBuilder()
            .setObjectId("wifi_rssi")
            .setKey(wifiRssiKey)
            .setName("WiFi Signal")
            .setIcon("mdi:wifi")
            .setUnitOfMeasurement("dBm")
            .setAccuracyDecimals(0)
            .setDeviceClass("signal_strength")
            .setStateClass(Api.SensorStateClass.STATE_CLASS_MEASUREMENT)
            .build()

    private fun buildProximityEntity(): Api.ListEntitiesBinarySensorResponse =
        Api.ListEntitiesBinarySensorResponse.newBuilder()
            .setObjectId("proximity")
            .setKey(proximityKey)
            .setName("Proximity")
            .setIcon("mdi:hand-wave")
            .setDeviceClass("occupancy")
            .build()

    private fun buildLightEntity(): Api.ListEntitiesSensorResponse =
        Api.ListEntitiesSensorResponse.newBuilder()
            .setObjectId("ambient_light")
            .setKey(lightKey)
            .setName("Ambient Light")
            .setIcon("mdi:brightness-5")
            .setUnitOfMeasurement("lx")
            .setAccuracyDecimals(0)
            .setDeviceClass("illuminance")
            .setStateClass(Api.SensorStateClass.STATE_CLASS_MEASUREMENT)
            .build()

    private fun buildPressureEntity(): Api.ListEntitiesSensorResponse =
        Api.ListEntitiesSensorResponse.newBuilder()
            .setObjectId("barometric_pressure")
            .setKey(pressureKey)
            .setName("Barometric Pressure")
            .setIcon("mdi:gauge")
            .setUnitOfMeasurement("hPa")
            .setAccuracyDecimals(1)
            .setDeviceClass("atmospheric_pressure")
            .setStateClass(Api.SensorStateClass.STATE_CLASS_MEASUREMENT)
            .build()

    private fun buildScreenStateEntity(): Api.ListEntitiesBinarySensorResponse =
        Api.ListEntitiesBinarySensorResponse.newBuilder()
            .setObjectId("screen_state")
            .setKey(screenStateKey)
            .setName("Screen")
            .setIcon("mdi:cellphone")
            .build()

    private fun buildNoiseEntity(): Api.ListEntitiesSensorResponse =
        Api.ListEntitiesSensorResponse.newBuilder()
            .setObjectId("ambient_noise")
            .setKey(noiseKey)
            .setName("Ambient Noise")
            .setIcon("mdi:microphone")
            .setUnitOfMeasurement("dB")
            .setAccuracyDecimals(0)
            .setDeviceClass("sound_pressure")
            .setStateClass(Api.SensorStateClass.STATE_CLASS_MEASUREMENT)
            .build()

    // --- State builders ---

    private fun buildBatteryState(): Api.SensorStateResponse =
        Api.SensorStateResponse.newBuilder()
            .setKey(batteryLevelKey)
            .setState(batteryLevel)
            .setMissingState(false)
            .build()

    private fun buildChargingState(): Api.BinarySensorStateResponse =
        Api.BinarySensorStateResponse.newBuilder()
            .setKey(chargingKey)
            .setState(isCharging)
            .setMissingState(false)
            .build()

    private fun buildWifiRssiState(): Api.SensorStateResponse =
        Api.SensorStateResponse.newBuilder()
            .setKey(wifiRssiKey)
            .setState(wifiRssi)
            .setMissingState(false)
            .build()

    private fun buildProximityState(): Api.BinarySensorStateResponse =
        Api.BinarySensorStateResponse.newBuilder()
            .setKey(proximityKey)
            .setState(isNear)
            .setMissingState(false)
            .build()

    private fun buildLightState(): Api.SensorStateResponse =
        Api.SensorStateResponse.newBuilder()
            .setKey(lightKey)
            .setState(lightLux)
            .setMissingState(false)
            .build()

    private fun buildPressureState(): Api.SensorStateResponse =
        Api.SensorStateResponse.newBuilder()
            .setKey(pressureKey)
            .setState(pressure)
            .setMissingState(false)
            .build()

    private fun buildScreenState(): Api.BinarySensorStateResponse =
        Api.BinarySensorStateResponse.newBuilder()
            .setKey(screenStateKey)
            .setState(screenOn)
            .setMissingState(false)
            .build()

    private fun buildNoiseState(): Api.SensorStateResponse =
        Api.SensorStateResponse.newBuilder()
            .setKey(noiseKey)
            .setState(noiseDb)
            .setMissingState(false)
            .build()

    override fun stop() {
        if (!started) return
        started = false
        noisePollRunning = false
        handler.removeCallbacksAndMessages(null)
        sensorManager.unregisterListener(hwSensorListener)
        try { context.unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
        try { context.unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        audioRecord?.let {
            try { it.stop(); it.release() } catch (_: Exception) {}
        }
        audioRecord = null
        Log.i(tag, "Sensors stopped")
    }
}
