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
 * HA select for the camera's rotation override — a per-mount static setting.
 *
 * "auto" uses the raw sensor output (no software rotation) — appropriate for
 * phones physically mounted landscape with the back camera aligned naturally.
 * Numeric options (0/90/180/270) force a software rotation of that many
 * degrees regardless of mount. 90/270 produce a portrait stream (dimensions
 * swap), which most video consumers — including Frigate — squish into their
 * fixed landscape viewport, so stick with 0 or 180 for wall-mounted cams.
 */
class CameraRotationSelect(
    private val configStore: ConfigStore,
    private val scope: CoroutineScope,
    private val initial: DeviceConfig,
    private val restart: () -> Unit,
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "CameraRotationSelect"
    private val tag = "CameraRotationSelect"

    private val key = 811
    private val objectId = "camera_rotation"
    private val options = listOf("auto", "0", "90", "180", "270")

    companion object {
        /** Resolve a label to an explicit rotation in degrees, or null for auto. */
        fun override(label: String): Int? = when (label) {
            "0" -> 0
            "90" -> 90
            "180" -> 180
            "270" -> 270
            else -> null
        }
    }

    override fun getEntities(): List<MessageLite> = listOf(
        Api.ListEntitiesSelectResponse.newBuilder()
            .setObjectId(objectId)
            .setKey(key)
            .setName("Camera Rotation")
            .setIcon("mdi:rotate-3d-variant")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .addAllOptions(options)
            .build(),
    )

    override fun getStates(): List<MessageLite> = listOf(
        Api.SelectStateResponse.newBuilder()
            .setKey(key)
            .setState(normalize(initial.cameraRotation))
            .build(),
    )

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg !is Api.SelectCommandRequest) return emptyList()
        if (msg.key != key) return emptyList()
        val chosen = normalize(msg.state)

        Log.i(tag, "Camera rotation -> $chosen — writing & restarting")

        val ack = Api.SelectStateResponse.newBuilder()
            .setKey(key)
            .setState(chosen)
            .build()
        broadcast(ack)

        scope.launch {
            val cur = configStore.config.first()
            configStore.update(cur.copy(cameraRotation = chosen))
            delay(300)
            restart()
        }

        return listOf(ack)
    }

    private fun normalize(raw: String): String =
        if (raw in options) raw else "auto"
}
