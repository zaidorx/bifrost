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
 * Exposes an HA select entity for camera capture resolution.
 * Options: "480p", "720p", "1080p". Selection writes to ConfigStore and
 * restarts the service so WebRtcCameraManager picks up the new size.
 */
class CameraResolutionSelect(
    private val configStore: ConfigStore,
    private val scope: CoroutineScope,
    private val initial: DeviceConfig,
    private val restart: () -> Unit,
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "CameraResolutionSelect"
    private val tag = "CameraResolutionSelect"

    private val key = 810
    private val objectId = "camera_resolution"
    private val options = listOf("480p", "720p", "1080p")

    companion object {
        /** Parse a resolution label to (width, height). Falls back to 720p on unknown. */
        fun dimensions(label: String): Pair<Int, Int> = when (label) {
            "480p" -> 640 to 480
            "1080p" -> 1920 to 1080
            else -> 1280 to 720
        }
    }

    override fun getEntities(): List<MessageLite> = listOf(
        Api.ListEntitiesSelectResponse.newBuilder()
            .setObjectId(objectId)
            .setKey(key)
            .setName("Camera Resolution")
            .setIcon("mdi:image-size-select-large")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .addAllOptions(options)
            .build(),
    )

    override fun getStates(): List<MessageLite> = listOf(
        Api.SelectStateResponse.newBuilder()
            .setKey(key)
            .setState(currentValue(initial.cameraResolution))
            .build(),
    )

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg !is Api.SelectCommandRequest) return emptyList()
        if (msg.key != key) return emptyList()
        val chosen = currentValue(msg.state)

        Log.i(tag, "Camera resolution -> $chosen — writing & restarting")

        val ack = Api.SelectStateResponse.newBuilder()
            .setKey(key)
            .setState(chosen)
            .build()
        broadcast(ack)

        scope.launch {
            val cur = configStore.config.first()
            configStore.update(cur.copy(cameraResolution = chosen))
            delay(300)
            restart()
        }

        return listOf(ack)
    }

    /** Normalize to a known option so unknown values silently fall back to 720p. */
    private fun currentValue(raw: String): String =
        if (raw in options) raw else "720p"
}
