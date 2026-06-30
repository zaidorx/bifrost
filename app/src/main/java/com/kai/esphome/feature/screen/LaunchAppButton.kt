package com.kai.esphome.feature.screen

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.MainActivity
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api

/**
 * ESPHome button entity that launches/brings the app to foreground.
 * Useful when another app has taken over the screen on the kiosk.
 */
class LaunchAppButton(
    private val context: Context,
) : FeatureModule {

    override val name = "LaunchApp"
    private val tag = "LaunchApp"
    private val entityKey = 503

    override fun getEntities(): List<MessageLite> = listOf(buildEntityResponse())

    override fun getStates(): List<MessageLite> = emptyList()

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg !is Api.ButtonCommandRequest || msg.key != entityKey) return emptyList()

        Log.i(tag, "Launching app to foreground")
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        context.startActivity(intent)
        return emptyList()
    }

    private fun buildEntityResponse(): Api.ListEntitiesButtonResponse {
        return Api.ListEntitiesButtonResponse.newBuilder()
            .setObjectId("android_launch_app")
            .setKey(entityKey)
            .setName("Launch App")
            .setIcon("mdi:cellphone-link")
            .build()
    }
}
