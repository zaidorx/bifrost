package com.kai.esphome.feature.screen

import android.content.Context
import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.data.ConfigStore
import com.kai.esphome.data.DeviceConfig
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Motion-aware auto-dim controller.
 *
 * Exposes ESPHome entities to configure the auto-dim behaviour from HA
 * (keys 600-608, see the per-module allocation map in EspHomeService):
 *   - Switch "Auto Dim" (600) — enable/disable
 *   - Number "Dim Brightness" (601) — screen level when dimmed (1-100%)
 *   - Number "Night Dim Brightness" (602)
 *   - Number "Idle Timeout" (603) — minutes of inactivity before dim (1-30)
 *   - Text "Motion Sensor" (604) — HA binary_sensor entity ID for presence
 *   - Number "Motion Presence" (605) — 0=clear, 1=detected (HA writes this)
 *   - Number "Motion Grace" (606) — seconds after motion clears before dim (0-300)
 *   - Number "Day/Night Start Hour" (607/608)
 *
 * StateFlows let MainActivity read the current values for the idle watcher.
 */
class MotionAwareAutoDim(
    private val context: Context,
    private val broadcast: (MessageLite) -> Unit,
    private val scope: CoroutineScope,
    initialConfig: DeviceConfig,
) : FeatureModule {

    override val name = "MotionAutoDim"
    private val tag = "MotionAutoDim"

    // Own a private contiguous key block (600-608). These were previously
    // scattered across 503/510-515/520-521 and collided with LaunchAppButton
    // (503), MicMuteSwitch (510), and UpdateFeature's button+status (510/511).
    // ESPHome entity keys must be unique per device — keep this block distinct
    // from every other module's keys (see the allocation map in EspHomeService).
    private val switchKey = 600
    private val dayDimKey = 601
    private val nightDimKey = 602
    private val timeoutKey = 603
    private val sensorKey = 604
    private val presenceKey = 605
    private val graceKey = 606
    private val dayStartKey = 607
    private val nightStartKey = 608

    private var enabled = initialConfig.autoDimEnabled
    private var dayDimPct = initialConfig.dayDimBrightness.coerceIn(1, 100)
    private var nightDimPct = initialConfig.nightDimBrightness.coerceIn(1, 100)
    private var timeoutMin = initialConfig.idleTimeoutMin.coerceIn(1, 30)
    private var sensorEntity = initialConfig.motionSensorEntity
    private var motionPresent = false
    private var graceSec = initialConfig.motionGraceSec.coerceIn(0, 300)
    private var dayStartHourVal = initialConfig.dayStartHour.coerceIn(0, 23)
    private var nightStartHourVal = initialConfig.nightStartHour.coerceIn(0, 23)
    private var sunStateAbove: Boolean? = null  // null = unknown, use hour fallback

    private val configStore by lazy { ConfigStore(context) }

    companion object {
        private val _isActive = MutableStateFlow(true)
        private val _dimBrightness01 = MutableStateFlow(0.04f)
        private val _idleTimeoutMs = MutableStateFlow(300_000L)
        private val _motionPresent = MutableStateFlow(false)
        private val _motionGraceMs = MutableStateFlow(60_000L)

        val isActive: StateFlow<Boolean> = _isActive
        val dimBrightness01: StateFlow<Float> = _dimBrightness01
        val idleTimeoutMs: StateFlow<Long> = _idleTimeoutMs
        val motionPresent: StateFlow<Boolean> = _motionPresent
        val motionGraceMs: StateFlow<Long> = _motionGraceMs
    }

    init {
        pushStateFlows()
    }

    private fun pushStateFlows() {
        _isActive.value = enabled
        val isDay = when {
            sunStateAbove != null -> sunStateAbove!!
            else -> {
                val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                dayStartHourVal <= nightStartHourVal &&
                    hour in dayStartHourVal until nightStartHourVal
            }
        }
        val activeDimPct = if (isDay) dayDimPct else nightDimPct
        _dimBrightness01.value = activeDimPct / 100f
        _idleTimeoutMs.value = timeoutMin * 60_000L
        _motionPresent.value = motionPresent
        _motionGraceMs.value = graceSec * 1_000L
    }

    private fun persistConfig() {
        scope.launch {
            val cur = configStore.config.first()
            configStore.update(cur.copy(
                autoDimEnabled = enabled,
                dayDimBrightness = dayDimPct,
                nightDimBrightness = nightDimPct,
                idleTimeoutMin = timeoutMin,
                motionSensorEntity = sensorEntity,
                motionGraceSec = graceSec,
                dayStartHour = dayStartHourVal,
                nightStartHour = nightStartHourVal,
            ))
        }
    }

    // ─── ESPHome entity interface ───────────────────────────────

    override fun getEntities(): List<MessageLite> = listOf(
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("auto_dim")
            .setKey(switchKey)
            .setName("Auto Dim")
            .setIcon("mdi:brightness-auto")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .build(),
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("day_dim_brightness")
            .setKey(dayDimKey)
            .setName("Day Dim Brightness")
            .setIcon("mdi:brightness-5")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(1f).setMaxValue(100f).setStep(1f)
            .setMode(Api.NumberMode.NUMBER_MODE_SLIDER)
            .setUnitOfMeasurement("%")
            .build(),
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("night_dim_brightness")
            .setKey(nightDimKey)
            .setName("Night Dim Brightness")
            .setIcon("mdi:brightness-3")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(1f).setMaxValue(100f).setStep(1f)
            .setMode(Api.NumberMode.NUMBER_MODE_SLIDER)
            .setUnitOfMeasurement("%")
            .build(),
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("idle_timeout")
            .setKey(timeoutKey)
            .setName("Idle Timeout")
            .setIcon("mdi:timer-outline")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(1f).setMaxValue(30f).setStep(1f)
            .setMode(Api.NumberMode.NUMBER_MODE_SLIDER)
            .setUnitOfMeasurement("min")
            .build(),
        Api.ListEntitiesTextResponse.newBuilder()
            .setObjectId("motion_sensor")
            .setKey(sensorKey)
            .setName("Motion Sensor")
            .setIcon("mdi:motion-sensor")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinLength(0).setMaxLength(255)
            .build(),
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("motion_presence")
            .setKey(presenceKey)
            .setName("Motion Presence")
            .setIcon("mdi:walk")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_DIAGNOSTIC)
            .setMinValue(0f).setMaxValue(1f).setStep(1f)
            .setMode(Api.NumberMode.NUMBER_MODE_BOX)
            .build(),
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("motion_grace")
            .setKey(graceKey)
            .setName("Motion Grace")
            .setIcon("mdi:timer-sand")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(0f).setMaxValue(300f).setStep(5f)
            .setMode(Api.NumberMode.NUMBER_MODE_SLIDER)
            .setUnitOfMeasurement("s")
            .build(),
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("day_start_hour")
            .setKey(dayStartKey)
            .setName("Day Start Hour")
            .setIcon("mdi:weather-sunset-up")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(0f).setMaxValue(23f).setStep(1f)
            .setMode(Api.NumberMode.NUMBER_MODE_BOX)
            .setUnitOfMeasurement("h")
            .build(),
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("night_start_hour")
            .setKey(nightStartKey)
            .setName("Night Start Hour")
            .setIcon("mdi:weather-sunset-down")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(0f).setMaxValue(23f).setStep(1f)
            .setMode(Api.NumberMode.NUMBER_MODE_BOX)
            .setUnitOfMeasurement("h")
            .build(),
    )

    override fun getStates(): List<MessageLite> = listOf(
        Api.SwitchStateResponse.newBuilder().setKey(switchKey).setState(enabled).build(),
        Api.NumberStateResponse.newBuilder().setKey(dayDimKey).setState(dayDimPct.toFloat()).build(),
        Api.NumberStateResponse.newBuilder().setKey(nightDimKey).setState(nightDimPct.toFloat()).build(),
        Api.NumberStateResponse.newBuilder().setKey(timeoutKey).setState(timeoutMin.toFloat()).build(),
        Api.TextStateResponse.newBuilder().setKey(sensorKey).setState(sensorEntity).build(),
        Api.NumberStateResponse.newBuilder().setKey(presenceKey).setState(if (motionPresent) 1f else 0f).build(),
        Api.NumberStateResponse.newBuilder().setKey(graceKey).setState(graceSec.toFloat()).build(),
        Api.NumberStateResponse.newBuilder().setKey(dayStartKey).setState(dayStartHourVal.toFloat()).build(),
        Api.NumberStateResponse.newBuilder().setKey(nightStartKey).setState(nightStartHourVal.toFloat()).build(),
    )

    override fun onClientConnected() {
        if (sensorEntity.isNotEmpty()) {
            broadcast(Api.SubscribeHomeAssistantStatesRequest.getDefaultInstance())
            Log.i(tag, "Subscribed to HA states for motion sensor: $sensorEntity")
        }
    }

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.HomeAssistantStateResponse -> {
                if (sensorEntity.isNotEmpty() && msg.entityId == sensorEntity) {
                    val detected = msg.state == "on" || msg.state.matches(Regex("\\d+")) && msg.state.toInt() > 0
                    if (detected != motionPresent) {
                        motionPresent = detected
                        pushStateFlows()
                        Log.i(tag, "Motion from HA: ${msg.entityId} = ${msg.state}")
                    }
                }
                if (msg.entityId == "sun.sun" && (msg.attribute.isEmpty() || msg.attribute == "state")) {
                    val above = msg.state == "above_horizon"
                    if (sunStateAbove != above) {
                        sunStateAbove = above
                        pushStateFlows()
                        Log.i(tag, "Sun state from HA: ${if (above) "above" else "below"} horizon")
                    }
                }
                emptyList()
            }
            is Api.SwitchCommandRequest -> {
                if (msg.key == switchKey) {
                    enabled = msg.state
                    Log.i(tag, "Auto-dim ${if (enabled) "ON" else "OFF"}")
                    pushStateFlows()
                    persistConfig()
                    listOf(Api.SwitchStateResponse.newBuilder()
                        .setKey(switchKey).setState(enabled).build())
                } else emptyList()
            }
            is Api.NumberCommandRequest -> when (msg.key) {
                dayDimKey -> {
                    dayDimPct = msg.state.toInt().coerceIn(1, 100)
                    Log.i(tag, "Day dim brightness set to $dayDimPct%")
                    pushStateFlows()
                    persistConfig()
                    listOf(Api.NumberStateResponse.newBuilder()
                        .setKey(dayDimKey).setState(dayDimPct.toFloat()).build())
                }
                nightDimKey -> {
                    nightDimPct = msg.state.toInt().coerceIn(1, 100)
                    Log.i(tag, "Night dim brightness set to $nightDimPct%")
                    pushStateFlows()
                    persistConfig()
                    listOf(Api.NumberStateResponse.newBuilder()
                        .setKey(nightDimKey).setState(nightDimPct.toFloat()).build())
                }
                timeoutKey -> {
                    timeoutMin = msg.state.toInt().coerceIn(1, 30)
                    Log.i(tag, "Idle timeout set to ${timeoutMin}min")
                    pushStateFlows()
                    persistConfig()
                    listOf(Api.NumberStateResponse.newBuilder()
                        .setKey(timeoutKey).setState(timeoutMin.toFloat()).build())
                }
                presenceKey -> {
                    motionPresent = msg.state > 0f
                    Log.i(tag, "Motion presence: ${if (motionPresent) "detected" else "clear"}")
                    pushStateFlows()
                    listOf(Api.NumberStateResponse.newBuilder()
                        .setKey(presenceKey).setState(if (motionPresent) 1f else 0f).build())
                }
                graceKey -> {
                    graceSec = msg.state.toInt().coerceIn(0, 300)
                    Log.i(tag, "Motion grace set to ${graceSec}s")
                    pushStateFlows()
                    persistConfig()
                    listOf(Api.NumberStateResponse.newBuilder()
                        .setKey(graceKey).setState(graceSec.toFloat()).build())
                }
                dayStartKey -> {
                    dayStartHourVal = msg.state.toInt().coerceIn(0, 23)
                    Log.i(tag, "Day start hour set to ${dayStartHourVal}:00")
                    pushStateFlows()
                    persistConfig()
                    listOf(Api.NumberStateResponse.newBuilder()
                        .setKey(dayStartKey).setState(dayStartHourVal.toFloat()).build())
                }
                nightStartKey -> {
                    nightStartHourVal = msg.state.toInt().coerceIn(0, 23)
                    Log.i(tag, "Night start hour set to ${nightStartHourVal}:00")
                    pushStateFlows()
                    persistConfig()
                    listOf(Api.NumberStateResponse.newBuilder()
                        .setKey(nightStartKey).setState(nightStartHourVal.toFloat()).build())
                }
                else -> emptyList()
            }
            is Api.TextCommandRequest -> {
                if (msg.key == sensorKey) {
                    sensorEntity = msg.state
                    Log.i(tag, "Motion sensor entity set to: $sensorEntity")
                    persistConfig()
                    listOf(Api.TextStateResponse.newBuilder()
                        .setKey(sensorKey).setState(sensorEntity).build())
                } else emptyList()
            }
            else -> emptyList()
        }
    }
}
