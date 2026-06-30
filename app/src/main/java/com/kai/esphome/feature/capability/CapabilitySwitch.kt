package com.kai.esphome.feature.capability

import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.data.ConfigStore
import com.kai.esphome.data.DeviceConfig
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Exposes each major subsystem as an HA switch under the ESPHome device card.
 * Toggling a switch writes the flag to ConfigStore and restarts the service so
 * the corresponding subsystem is actually started/stopped (startup-gated).
 */
class CapabilitySwitch(
    private val configStore: ConfigStore,
    private val scope: CoroutineScope,
    private val initial: DeviceConfig,
    private val restart: () -> Unit,
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "CapabilitySwitch"
    private val tag = "CapabilitySwitch"

    private data class Cap(
        val key: Int,
        val objectId: String,
        val label: String,
        val icon: String,
        val get: (DeviceConfig) -> Boolean,
        val set: (DeviceConfig, Boolean) -> DeviceConfig,
    )

    private val caps = listOf(
        Cap(800, "cap_ble_proxy", "BLE Proxy", "mdi:bluetooth",
            { it.bleEnabled }, { c, v -> c.copy(bleEnabled = v) }),
        Cap(801, "cap_sensors", "Sensors", "mdi:gauge",
            { it.sensorsEnabled }, { c, v -> c.copy(sensorsEnabled = v) }),
        Cap(802, "cap_media_player", "Media Player", "mdi:play-circle",
            { it.mediaPlayerEnabled }, { c, v -> c.copy(mediaPlayerEnabled = v) }),
        Cap(803, "cap_camera", "Camera", "mdi:camera",
            { it.cameraEnabled }, { c, v -> c.copy(cameraEnabled = v) }),
        Cap(804, "cap_voice_assistant", "Voice Assistant", "mdi:microphone",
            { it.voiceAssistantEnabled }, { c, v -> c.copy(voiceAssistantEnabled = v) }),
        Cap(805, "cap_sendspin", "SendSpin", "mdi:music",
            { it.sendspinEnabled }, { c, v -> c.copy(sendspinEnabled = v) }),
        Cap(806, "cap_kiosk_dashboard", "Kiosk Dashboard", "mdi:web",
            { it.webviewEnabled }, { c, v -> c.copy(webviewEnabled = v) }),
        Cap(807, "cap_battery_management", "Battery Management", "mdi:battery-charging",
            { it.batteryManagementEnabled }, { c, v -> c.copy(batteryManagementEnabled = v) }),
        Cap(808, "cap_keep_screen_on", "Keep Screen On", "mdi:monitor-screenshot",
            { it.keepScreenOn }, { c, v -> c.copy(keepScreenOn = v) }),
    )

    override fun getEntities(): List<MessageLite> = caps.map { c ->
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId(c.objectId)
            .setKey(c.key)
            .setName(c.label)
            .setIcon(c.icon)
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .build()
    }

    override fun getStates(): List<MessageLite> = caps.map { c ->
        Api.SwitchStateResponse.newBuilder()
            .setKey(c.key)
            .setState(c.get(initial))
            .build()
    }

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg !is Api.SwitchCommandRequest) return emptyList()
        val cap = caps.firstOrNull { it.key == msg.key } ?: return emptyList()

        Log.i(tag, "Capability ${cap.objectId} -> ${msg.state} — writing & restarting")

        val ack = Api.SwitchStateResponse.newBuilder()
            .setKey(cap.key)
            .setState(msg.state)
            .build()
        broadcast(ack)

        scope.launch {
            val cur = configStore.config.first()
            configStore.update(cap.set(cur, msg.state))
            // Let the ack flush over the wire before we tear the connection down
            delay(300)
            restart()
        }

        return listOf(ack)
    }
}
