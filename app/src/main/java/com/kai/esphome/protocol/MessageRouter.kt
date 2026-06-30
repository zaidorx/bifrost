package com.kai.esphome.protocol

import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule

/**
 * Routes incoming ESPHome API messages to registered feature modules
 * and collects their responses.
 */
class MessageRouter(
    private val features: List<FeatureModule>,
) {
    private val tag = "MessageRouter"

    fun route(msg: MessageLite): List<MessageLite> {
        val responses = mutableListOf<MessageLite>()

        for (feature in features) {
            try {
                responses.addAll(feature.handleMessage(msg))
            } catch (e: Exception) {
                Log.e(tag, "Feature ${feature.name} error handling ${msg::class.java.simpleName}: ${e.message}")
            }
        }

        if (responses.isEmpty()) {
            Log.d(tag, "No handler for message: ${msg::class.java.simpleName}")
        }

        return responses
    }

    fun onClientDisconnected() {
        for (feature in features) {
            try {
                feature.onClientDisconnected()
            } catch (e: Exception) {
                Log.e(tag, "Feature ${feature.name} disconnect error: ${e.message}")
            }
        }
    }
}
