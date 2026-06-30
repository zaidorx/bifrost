package com.kai.esphome.feature.screen

import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * LEGACY — superseded by MotionAwareAutoDim and no longer registered in
 * EspHomeService. Kept for reference only. Its key was bumped off 503 (which
 * LaunchAppButton owns) so the per-device key space stays collision-free even
 * if this is ever re-registered.
 *
 * HA-controlled switch that enables/disables the inactivity auto-dim +
 * dream-clock screen saver. When ON (the default), the Activity arms an
 * idle watcher that activates the dream clock and dims the screen to 4 %
 * after a period of no touches. When OFF, the watcher does nothing;
 * dream clock can still be toggled manually.
 */
class AutoDimSwitch(
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "AutoDim"
    private val tag = "AutoDim"
    private val entityKey = 509  // legacy/unregistered; was 503 (LaunchAppButton)

    override fun getEntities(): List<MessageLite> = listOf(buildEntityResponse())
    override fun getStates(): List<MessageLite> = listOf(buildStateResponse())

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg !is Api.SwitchCommandRequest || msg.key != entityKey) return emptyList()
        Log.i(tag, "Auto-dim ${if (msg.state) "ON" else "OFF"}")
        _isActive.value = msg.state
        return listOf(buildStateResponse())
    }

    private fun buildEntityResponse(): Api.ListEntitiesSwitchResponse =
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("android_auto_dim")
            .setKey(entityKey)
            .setName("Auto Dim")
            .setIcon("mdi:brightness-auto")
            .build()

    private fun buildStateResponse(): Api.SwitchStateResponse =
        Api.SwitchStateResponse.newBuilder()
            .setKey(entityKey)
            .setState(_isActive.value)
            .build()

    companion object {
        // Default ON — kiosks in wall mounts are the expected deployment.
        private val _isActive = MutableStateFlow(true)
        val isActive: StateFlow<Boolean> = _isActive
    }
}
