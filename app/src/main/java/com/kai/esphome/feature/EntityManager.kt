package com.kai.esphome.feature

import com.google.protobuf.MessageLite
import com.kai.esphome.proto.Api

/**
 * Core feature module that handles DeviceInfoRequest, ListEntitiesRequest,
 * and SubscribeStatesRequest by collecting responses from all feature modules.
 */
class EntityManager(
    private val deviceName: String,
    private val friendlyName: String,
    private val macAddress: String,
    private val bluetoothMac: String,
    private val bleFeatureFlags: Int,
    private val voiceAssistantFlags: Int = 0,
    private val features: List<FeatureModule>,
) : FeatureModule {

    override val name = "EntityManager"

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.DeviceInfoRequest -> listOf(buildDeviceInfoResponse())
            is Api.ListEntitiesRequest -> {
                val responses = mutableListOf<MessageLite>()
                for (feature in features) {
                    responses.addAll(feature.getEntities())
                }
                responses.add(Api.ListEntitiesDoneResponse.getDefaultInstance())
                responses
            }
            is Api.SubscribeStatesRequest -> {
                val responses = mutableListOf<MessageLite>()
                for (feature in features) {
                    responses.addAll(feature.getStates())
                    feature.onClientConnected()
                }
                responses
            }
            else -> emptyList()
        }
    }

    private fun buildDeviceInfoResponse(): Api.DeviceInfoResponse {
        return Api.DeviceInfoResponse.newBuilder()
            .setUsesPassword(false)
            .setName(deviceName)
            .setFriendlyName(friendlyName)
            .setProjectName("Kai.Bifrost")
            .setProjectVersion("1.0.0")
            .setEsphomeVersion("2025.9.0")
            .setMacAddress(macAddress)
            .setManufacturer("Kai")
            .setModel("Android Phone")
            .setBluetoothProxyFeatureFlags(bleFeatureFlags)
            .setBluetoothMacAddress(bluetoothMac)
            .setVoiceAssistantFeatureFlags(voiceAssistantFlags)
            .build()
    }
}
