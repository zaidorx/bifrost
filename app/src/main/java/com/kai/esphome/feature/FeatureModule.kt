package com.kai.esphome.feature

import com.google.protobuf.MessageLite

/**
 * Base interface for ESPHome feature modules (BLE proxy, sensors, media player, camera).
 * Each module handles relevant messages and returns response messages.
 */
interface FeatureModule {
    val name: String

    /** Handle command/subscription messages (not ListEntities or SubscribeStates — those go through EntityManager). */
    fun handleMessage(msg: MessageLite): List<MessageLite>

    /** Return entity listing responses for ListEntitiesRequest. Called by EntityManager only. */
    fun getEntities(): List<MessageLite> = emptyList()

    /** Return current state responses for SubscribeStatesRequest. Called by EntityManager only. */
    fun getStates(): List<MessageLite> = emptyList()

    fun onClientConnected() {}
    fun onClientDisconnected() {}
    fun stop() {}
}
