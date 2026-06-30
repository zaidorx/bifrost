package com.kai.esphome.feature.battery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.data.ConfigStore
import com.kai.esphome.data.DeviceConfig
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Manages phone battery charging via an HA smart switch.
 *
 * Exposes config as ESPHome entities on the HA device card:
 *   - Switch: "Smart Charging" (enable/disable)
 *   - Text: "Charger Entity" (HA switch entity ID)
 *   - Number: "Charge Min %" (threshold to start charging)
 *   - Number: "Charge Max %" (threshold to stop charging)
 *
 * Sends HomeassistantActionRequest to toggle the charger switch.
 */
class BatteryManager(
    private val context: Context,
    private val broadcast: (MessageLite) -> Unit,
    private val scope: CoroutineScope,
    initialConfig: DeviceConfig,
) : FeatureModule {

    override val name = "BatteryManager"
    private val tag = "BatteryMgr"

    // Entity keys
    private val enabledKey = 400
    private val entityKey = 401
    private val minKey = 402
    private val maxKey = 403

    // State — initialized from persisted config
    private var enabled = initialConfig.batteryManagementEnabled
    private var chargerEntity = initialConfig.chargerSwitchEntity
    private var chargeMin = initialConfig.batteryChargeMin.toFloat()
    private var chargeMax = initialConfig.batteryChargeMax.toFloat()
    private var chargerOn: Boolean? = null
    private var lastBatteryLevel = -1
    private var started = false
    private var clientConnected = false

    private val configStore by lazy { ConfigStore(context) }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val batteryPct = if (scale > 0) (level * 100) / scale else 0

            lastBatteryLevel = batteryPct

            if (enabled && chargerEntity.isNotEmpty() && clientConnected) {
                evaluateCharging(batteryPct)
            }
        }
    }


    fun start() {
        if (started) return
        started = true
        context.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        Log.i(tag, "Battery mgmt started: enabled=$enabled entity=$chargerEntity range=${chargeMin.toInt()}-${chargeMax.toInt()}%")
    }

    private fun evaluateCharging(batteryPct: Int) {
        when {
            batteryPct >= chargeMax.toInt() && chargerOn != false -> {
                Log.i(tag, "Battery at $batteryPct% (>=${chargeMax.toInt()}%), turning OFF charger")
                callHaSwitch("switch.turn_off")
                chargerOn = false
            }
            batteryPct <= chargeMin.toInt() && chargerOn != true -> {
                Log.i(tag, "Battery at $batteryPct% (<=${chargeMin.toInt()}%), turning ON charger")
                callHaSwitch("switch.turn_on")
                chargerOn = true
            }
        }
    }

    private fun callHaSwitch(service: String) {
        val msg = Api.HomeassistantActionRequest.newBuilder()
            .setService(service)
            .addData(Api.HomeassistantServiceMap.newBuilder()
                .setKey("entity_id")
                .setValue(chargerEntity)
                .build())
            .setIsEvent(false)
            .build()
        broadcast(msg)
        Log.i(tag, "HA service call: $service -> $chargerEntity")
    }

    private fun persistConfig() {
        scope.launch {
            val config = configStore.config.first()
            configStore.update(config.copy(
                batteryManagementEnabled = enabled,
                chargerSwitchEntity = chargerEntity,
                batteryChargeMin = chargeMin.toInt(),
                batteryChargeMax = chargeMax.toInt(),
            ))
        }
    }

    // --- ESPHome entity interface ---

    override fun getEntities(): List<MessageLite> = listOf(
        // Switch: enable/disable
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("smart_charging")
            .setKey(enabledKey)
            .setName("Smart Charging")
            .setIcon("mdi:battery-heart-variant")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .build(),
        // Text: charger entity ID
        Api.ListEntitiesTextResponse.newBuilder()
            .setObjectId("charger_entity")
            .setKey(entityKey)
            .setName("Charger Entity")
            .setIcon("mdi:power-plug")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinLength(0)
            .setMaxLength(255)
            .build(),
        // Number: min charge %
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("charge_min")
            .setKey(minKey)
            .setName("Charge Min %")
            .setIcon("mdi:battery-arrow-down")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(5f)
            .setMaxValue(95f)
            .setStep(5f)
            .setMode(Api.NumberMode.NUMBER_MODE_SLIDER)
            .setUnitOfMeasurement("%")
            .build(),
        // Number: max charge %
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("charge_max")
            .setKey(maxKey)
            .setName("Charge Max %")
            .setIcon("mdi:battery-arrow-up")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(5f)
            .setMaxValue(95f)
            .setStep(5f)
            .setMode(Api.NumberMode.NUMBER_MODE_SLIDER)
            .setUnitOfMeasurement("%")
            .build(),
    )

    override fun getStates(): List<MessageLite> = listOf(
        Api.SwitchStateResponse.newBuilder()
            .setKey(enabledKey)
            .setState(enabled)
            .build(),
        Api.TextStateResponse.newBuilder()
            .setKey(entityKey)
            .setState(chargerEntity)
            .build(),
        Api.NumberStateResponse.newBuilder()
            .setKey(minKey)
            .setState(chargeMin)
            .build(),
        Api.NumberStateResponse.newBuilder()
            .setKey(maxKey)
            .setState(chargeMax)
            .build(),
    )

    override fun onClientConnected() {
        clientConnected = true
        if (enabled && chargerEntity.isNotEmpty() && lastBatteryLevel >= 0) {
            Log.i(tag, "Client connected, evaluating battery at $lastBatteryLevel%")
            evaluateCharging(lastBatteryLevel)
        }
    }

    override fun onClientDisconnected() {
        clientConnected = false
    }

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.SwitchCommandRequest -> {
                if (msg.key == enabledKey) {
                    enabled = msg.state
                    Log.i(tag, "Smart charging ${if (enabled) "enabled" else "disabled"}")
                    persistConfig()
                    listOf(Api.SwitchStateResponse.newBuilder()
                        .setKey(enabledKey).setState(enabled).build())
                } else emptyList()
            }
            is Api.TextCommandRequest -> {
                if (msg.key == entityKey) {
                    chargerEntity = msg.state
                    chargerOn = null  // reset state since entity changed
                    Log.i(tag, "Charger entity set to: $chargerEntity")
                    persistConfig()
                    listOf(Api.TextStateResponse.newBuilder()
                        .setKey(entityKey).setState(chargerEntity).build())
                } else emptyList()
            }
            is Api.NumberCommandRequest -> {
                when (msg.key) {
                    minKey -> {
                        chargeMin = msg.state
                        Log.i(tag, "Charge min set to: ${chargeMin.toInt()}%")
                        persistConfig()
                        listOf(Api.NumberStateResponse.newBuilder()
                            .setKey(minKey).setState(chargeMin).build())
                    }
                    maxKey -> {
                        chargeMax = msg.state
                        Log.i(tag, "Charge max set to: ${chargeMax.toInt()}%")
                        persistConfig()
                        listOf(Api.NumberStateResponse.newBuilder()
                            .setKey(maxKey).setState(chargeMax).build())
                    }
                    else -> emptyList()
                }
            }
            else -> emptyList()
        }
    }

    override fun stop() {
        if (!started) return
        started = false
        try { context.unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
        Log.i(tag, "Battery management stopped")
    }
}
