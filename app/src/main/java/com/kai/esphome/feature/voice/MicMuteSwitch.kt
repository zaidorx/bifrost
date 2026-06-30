package com.kai.esphome.feature.voice

import android.content.Context
import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * HA-controlled hardware-level mic mute. When ON, the AudioRecord is
 * released entirely — Wyoming wake, the ambient pipelines, and the HA
 * VA pipeline all stop receiving audio, and the Android privacy
 * indicator drops. When OFF, capture resumes if HA is still subscribed.
 *
 * State persists across reboots via a small SharedPreferences file so a
 * device that was muted from HA stays muted through power-cycles.
 */
class MicMuteSwitch(
    context: Context,
    @Suppress("UNUSED_PARAMETER") broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "MicMute"
    private val entityKey = 510
    private val prefs = context.getSharedPreferences(
        "kai_voice", Context.MODE_PRIVATE,
    )

    init {
        _isMuted.value = prefs.getBoolean(KEY_MUTED, false)
        Log.i(tag, "init muted=${_isMuted.value}")
    }

    override fun getEntities(): List<MessageLite> = listOf(buildEntityResponse())
    override fun getStates(): List<MessageLite> = listOf(buildStateResponse())

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg !is Api.SwitchCommandRequest || msg.key != entityKey) return emptyList()
        setMuted(msg.state)
        return listOf(buildStateResponse())
    }

    /** Toggle from anywhere (HA, in-app UI, …); persisted + broadcast. */
    fun setMuted(value: Boolean) {
        if (_isMuted.value == value) return
        _isMuted.value = value
        prefs.edit().putBoolean(KEY_MUTED, value).apply()
        Log.i(tag, "mic mute → $value")
    }

    private fun buildEntityResponse(): Api.ListEntitiesSwitchResponse =
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("android_mic_mute")
            .setKey(entityKey)
            .setName("Mic Mute")
            .setIcon("mdi:microphone-off")
            .build()

    private fun buildStateResponse(): Api.SwitchStateResponse =
        Api.SwitchStateResponse.newBuilder()
            .setKey(entityKey)
            .setState(_isMuted.value)
            .build()

    companion object {
        private const val tag = "MicMute"
        private const val KEY_MUTED = "mic_muted"

        private val _isMuted = MutableStateFlow(false)
        /** Observable mute state — collected by VoiceAssistantEntity to gate capture. */
        val isMuted: StateFlow<Boolean> = _isMuted
    }
}
