package com.kai.esphome.feature.screen

import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * ESPHome switch entity that controls the dream clock screen saver.
 * When ON, the Activity shows an analog clock instead of the WebView.
 * Toggled from HA automations or manually from the device.
 */
class DreamClockSwitch(
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "DreamClock"
    private val tag = "DreamClock"
    private val entityKey = 501
    private val invertedKey = 502

    override fun getEntities(): List<MessageLite> = listOf(
        buildEntityResponse(),
        buildInvertedEntityResponse(),
    )

    override fun getStates(): List<MessageLite> = listOf(
        buildStateResponse(),
        buildInvertedStateResponse(),
    )

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg !is Api.SwitchCommandRequest) return emptyList()

        return when (msg.key) {
            entityKey -> {
                Log.i(tag, "Dream clock ${if (msg.state) "ON" else "OFF"}")
                _isActive.value = msg.state
                listOf(buildStateResponse())
            }
            invertedKey -> {
                Log.i(tag, "Dream clock inverted ${if (msg.state) "ON" else "OFF"}")
                _isInverted.value = msg.state
                listOf(buildInvertedStateResponse())
            }
            else -> emptyList()
        }
    }

    /** Called from the Activity when the user taps the clock to dismiss it. */
    fun dismiss() {
        if (_isActive.value) {
            _isActive.value = false
            val state = buildStateResponse()
            broadcast(state)
        }
    }

    /** Called from the Activity's idle watcher when inactivity triggers the clock. */
    fun activate() {
        if (!_isActive.value) {
            _isActive.value = true
            val state = buildStateResponse()
            broadcast(state)
        }
    }

    private fun buildEntityResponse(): Api.ListEntitiesSwitchResponse {
        return Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("android_dream_clock")
            .setKey(entityKey)
            .setName("Dream Clock")
            .setIcon("mdi:clock-outline")
            .build()
    }

    private fun buildStateResponse(): Api.SwitchStateResponse {
        return Api.SwitchStateResponse.newBuilder()
            .setKey(entityKey)
            .setState(_isActive.value)
            .build()
    }

    private fun buildInvertedEntityResponse(): Api.ListEntitiesSwitchResponse {
        return Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("android_dream_clock_inverted")
            .setKey(invertedKey)
            .setName("Dream Clock Inverted")
            .setIcon("mdi:clock-fast")
            .build()
    }

    private fun buildInvertedStateResponse(): Api.SwitchStateResponse {
        return Api.SwitchStateResponse.newBuilder()
            .setKey(invertedKey)
            .setState(_isInverted.value)
            .build()
    }

    companion object {
        private val _isActive = MutableStateFlow(false)
        private val _isInverted = MutableStateFlow(false)

        /** Observable state for the Activity to watch. */
        val isActive: StateFlow<Boolean> = _isActive
        val isInverted: StateFlow<Boolean> = _isInverted
    }
}
