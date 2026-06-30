package com.kai.esphome.feature.screen

import android.content.Context
import android.provider.Settings
import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Exposes the Android screen brightness as an ESPHome light entity.
 * Brightness is controlled via Settings.System.SCREEN_BRIGHTNESS (0-255).
 * Requires WRITE_SETTINGS permission.
 */
class ScreenBrightnessEntity(
    private val context: Context,
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "ScreenBrightness"
    private val tag = "ScreenBrightness"
    private val entityKey = 500

    private var isOn = true
    private var brightness = 1.0f // 0.0-1.0

    init {
        instance = this
        // Read current system brightness
        try {
            val sysBrightness = Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                128
            )
            brightness = sysBrightness / 255f
            isOn = sysBrightness > 0
        } catch (_: Exception) {}
        _haBrightness.value = if (isOn) brightness else 0f
    }

    override fun getEntities(): List<MessageLite> = listOf(buildEntityResponse())

    override fun getStates(): List<MessageLite> = listOf(buildStateResponse())

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg !is Api.LightCommandRequest || msg.key != entityKey) return emptyList()

        if (msg.hasState) {
            isOn = msg.state
        }
        if (msg.hasBrightness) {
            brightness = msg.brightness.coerceIn(0f, 1f)
        }

        // Derive on/off from brightness when only brightness was sent,
        // otherwise honour the explicit state bit.
        if (brightness > 0f) isOn = true

        // Persist the requested brightness so auto-dim can restore it later.
        _haBrightness.value = if (isOn) brightness else 0f
        setSystemBrightness01(context, _haBrightness.value)
        Log.i(tag, "Brightness set to ${(brightness * 255).toInt()} (on=$isOn)")

        return listOf(buildStateResponse())
    }

    private fun buildEntityResponse(): Api.ListEntitiesLightResponse {
        return Api.ListEntitiesLightResponse.newBuilder()
            .setObjectId("android_screen_brightness")
            .setKey(entityKey)
            .setName("Screen Brightness")
            .setIcon("mdi:brightness-6")
            .addSupportedColorModes(Api.ColorMode.COLOR_MODE_BRIGHTNESS)
            .build()
    }

    /** Response from tracked values (what HA last set). */
    private fun buildStateResponse(): Api.LightStateResponse {
        return Api.LightStateResponse.newBuilder()
            .setKey(entityKey)
            .setState(isOn)
            .setBrightness(brightness)
            .setColorMode(Api.ColorMode.COLOR_MODE_BRIGHTNESS)
            .build()
    }

    /** Response from actual system brightness (what the screen is doing). */
    private fun buildActualStateResponse(): Api.LightStateResponse {
        val sysBrightness = try {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                128
            )
        } catch (_: Exception) { 128 }
        val actualBrightness = sysBrightness / 255f
        val actualIsOn = sysBrightness > 0
        return Api.LightStateResponse.newBuilder()
            .setKey(entityKey)
            .setState(actualIsOn)
            .setBrightness(actualBrightness)
            .setColorMode(Api.ColorMode.COLOR_MODE_BRIGHTNESS)
            .build()
    }

    companion object {
        private val _haBrightness = MutableStateFlow(1.0f)
        /**
         * Last brightness value (0..1) set via the HA light entity or read
         * from the system on init. Auto-dim restores to this when the
         * dream-clock ends.
         */
        val haBrightness: StateFlow<Float> = _haBrightness

        /** Reference for MainActivity to push state sync after auto-dim. */
        @Volatile
        var instance: ScreenBrightnessEntity? = null
            private set

        /**
         * Write a 0..1 brightness value to the Android system settings
         * WITHOUT updating the HA-tracked value — used by auto-dim so
         * the restore value isn't clobbered.
         */
        fun setSystemBrightness01(context: Context, value01: Float) {
            val clamped = value01.coerceIn(0f, 1f)
            val sys = if (clamped > 0f) (clamped * 255).toInt().coerceIn(1, 255) else 0
            try {
                Settings.System.putInt(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                Settings.System.putInt(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                    sys
                )
            } catch (_: Exception) {}
        }

        /**
         * Broadcast a LightStateResponse to HA reflecting the actual
         * system brightness (read from Settings.System), NOT the
         * HA-tracked value — used after auto-dim transitions so the
         * HA slider matches what the screen is doing.
         */
        fun syncState() {
            instance?.let { it.broadcast(it.buildActualStateResponse()) }
        }
    }
}
