package com.kai.esphome.protocol

import com.google.protobuf.MessageLite
import com.kai.esphome.proto.Api

/**
 * Maps ESPHome message type IDs to protobuf message classes.
 * IDs sourced from api.proto option (id) annotations.
 */
object MessageRegistry {

    private val idToParser: Map<Int, (ByteArray) -> MessageLite> = mapOf(
        // Handshake
        1 to { Api.HelloRequest.parseFrom(it) },
        2 to { Api.HelloResponse.parseFrom(it) },
        3 to { Api.AuthenticationRequest.parseFrom(it) },
        4 to { Api.AuthenticationResponse.parseFrom(it) },
        5 to { Api.DisconnectRequest.parseFrom(it) },
        6 to { Api.DisconnectResponse.parseFrom(it) },
        7 to { Api.PingRequest.parseFrom(it) },
        8 to { Api.PingResponse.parseFrom(it) },

        // Device info
        9 to { Api.DeviceInfoRequest.parseFrom(it) },
        10 to { Api.DeviceInfoResponse.parseFrom(it) },

        // Entities
        11 to { Api.ListEntitiesRequest.parseFrom(it) },
        12 to { Api.ListEntitiesBinarySensorResponse.parseFrom(it) },
        16 to { Api.ListEntitiesSensorResponse.parseFrom(it) },
        19 to { Api.ListEntitiesDoneResponse.parseFrom(it) },

        // Light
        15 to { Api.ListEntitiesLightResponse.parseFrom(it) },
        24 to { Api.LightStateResponse.parseFrom(it) },
        32 to { Api.LightCommandRequest.parseFrom(it) },

        // Switch
        17 to { Api.ListEntitiesSwitchResponse.parseFrom(it) },
        26 to { Api.SwitchStateResponse.parseFrom(it) },
        33 to { Api.SwitchCommandRequest.parseFrom(it) },

        // Select
        52 to { Api.ListEntitiesSelectResponse.parseFrom(it) },
        53 to { Api.SelectStateResponse.parseFrom(it) },
        54 to { Api.SelectCommandRequest.parseFrom(it) },

        // State subscriptions
        20 to { Api.SubscribeStatesRequest.parseFrom(it) },
        21 to { Api.BinarySensorStateResponse.parseFrom(it) },
        25 to { Api.SensorStateResponse.parseFrom(it) },

        // HA subscriptions & services
        28 to { Api.SubscribeLogsRequest.parseFrom(it) },
        34 to { Api.SubscribeHomeassistantServicesRequest.parseFrom(it) },
        35 to { Api.HomeassistantActionRequest.parseFrom(it) },
        36 to { Api.GetTimeRequest.parseFrom(it) },
        38 to { Api.SubscribeHomeAssistantStatesRequest.parseFrom(it) },
        39 to { Api.SubscribeHomeAssistantStateResponse.parseFrom(it) },
        40 to { Api.HomeAssistantStateResponse.parseFrom(it) },

        // Camera
        43 to { Api.ListEntitiesCameraResponse.parseFrom(it) },
        44 to { Api.CameraImageResponse.parseFrom(it) },
        45 to { Api.CameraImageRequest.parseFrom(it) },

        // Number
        49 to { Api.ListEntitiesNumberResponse.parseFrom(it) },
        50 to { Api.NumberStateResponse.parseFrom(it) },
        51 to { Api.NumberCommandRequest.parseFrom(it) },

        // Button
        61 to { Api.ListEntitiesButtonResponse.parseFrom(it) },
        62 to { Api.ButtonCommandRequest.parseFrom(it) },

        // Media player
        63 to { Api.ListEntitiesMediaPlayerResponse.parseFrom(it) },
        64 to { Api.MediaPlayerStateResponse.parseFrom(it) },
        65 to { Api.MediaPlayerCommandRequest.parseFrom(it) },

        // Text
        97 to { Api.ListEntitiesTextResponse.parseFrom(it) },
        98 to { Api.TextStateResponse.parseFrom(it) },
        99 to { Api.TextCommandRequest.parseFrom(it) },

        // BLE proxy
        66 to { Api.SubscribeBluetoothLEAdvertisementsRequest.parseFrom(it) },
        67 to { Api.BluetoothLEAdvertisementResponse.parseFrom(it) },
        80 to { Api.SubscribeBluetoothConnectionsFreeRequest.parseFrom(it) },
        81 to { Api.BluetoothConnectionsFreeResponse.parseFrom(it) },
        87 to { Api.UnsubscribeBluetoothLEAdvertisementsRequest.parseFrom(it) },
        93 to { Api.BluetoothLERawAdvertisementsResponse.parseFrom(it) },

        // Voice assistant
        89 to { Api.SubscribeVoiceAssistantRequest.parseFrom(it) },
        90 to { Api.VoiceAssistantRequest.parseFrom(it) },
        91 to { Api.VoiceAssistantResponse.parseFrom(it) },
        92 to { Api.VoiceAssistantEventResponse.parseFrom(it) },
        106 to { Api.VoiceAssistantAudio.parseFrom(it) },
        115 to { Api.VoiceAssistantTimerEventResponse.parseFrom(it) },
        119 to { Api.VoiceAssistantAnnounceRequest.parseFrom(it) },
        120 to { Api.VoiceAssistantAnnounceFinished.parseFrom(it) },
        121 to { Api.VoiceAssistantConfigurationRequest.parseFrom(it) },
        122 to { Api.VoiceAssistantConfigurationResponse.parseFrom(it) },
        123 to { Api.VoiceAssistantSetConfiguration.parseFrom(it) },
    )

    private val classToId: Map<Class<out MessageLite>, Int> = mapOf(
        // Handshake
        Api.HelloRequest::class.java to 1,
        Api.HelloResponse::class.java to 2,
        Api.AuthenticationRequest::class.java to 3,
        Api.AuthenticationResponse::class.java to 4,
        Api.DisconnectRequest::class.java to 5,
        Api.DisconnectResponse::class.java to 6,
        Api.PingRequest::class.java to 7,
        Api.PingResponse::class.java to 8,

        // Device info
        Api.DeviceInfoRequest::class.java to 9,
        Api.DeviceInfoResponse::class.java to 10,

        // Entities
        Api.ListEntitiesRequest::class.java to 11,
        Api.ListEntitiesBinarySensorResponse::class.java to 12,
        Api.ListEntitiesSensorResponse::class.java to 16,
        Api.ListEntitiesLightResponse::class.java to 15,
        Api.LightStateResponse::class.java to 24,
        Api.LightCommandRequest::class.java to 32,
        Api.ListEntitiesSwitchResponse::class.java to 17,
        Api.ListEntitiesDoneResponse::class.java to 19,

        // Select
        Api.ListEntitiesSelectResponse::class.java to 52,
        Api.SelectStateResponse::class.java to 53,
        Api.SelectCommandRequest::class.java to 54,

        // State subscriptions
        Api.SubscribeStatesRequest::class.java to 20,
        Api.BinarySensorStateResponse::class.java to 21,
        Api.SensorStateResponse::class.java to 25,
        Api.SwitchStateResponse::class.java to 26,

        // HA states & services
        Api.HomeassistantActionRequest::class.java to 35,
        Api.SubscribeHomeAssistantStatesRequest::class.java to 38,
        Api.SubscribeHomeAssistantStateResponse::class.java to 39,
        Api.HomeAssistantStateResponse::class.java to 40,

        // Camera
        Api.ListEntitiesCameraResponse::class.java to 43,
        Api.CameraImageResponse::class.java to 44,
        Api.CameraImageRequest::class.java to 45,

        // Number
        Api.ListEntitiesNumberResponse::class.java to 49,
        Api.NumberStateResponse::class.java to 50,

        // Media player
        Api.ListEntitiesButtonResponse::class.java to 61,
        Api.ButtonCommandRequest::class.java to 62,
        Api.ListEntitiesMediaPlayerResponse::class.java to 63,
        Api.MediaPlayerStateResponse::class.java to 64,
        Api.MediaPlayerCommandRequest::class.java to 65,

        // Text
        Api.ListEntitiesTextResponse::class.java to 97,
        Api.TextStateResponse::class.java to 98,

        // Text sensor (outgoing only — used for the update-status readout)
        Api.ListEntitiesTextSensorResponse::class.java to 18,
        Api.TextSensorStateResponse::class.java to 27,

        // BLE proxy
        Api.SubscribeBluetoothLEAdvertisementsRequest::class.java to 66,
        Api.BluetoothLEAdvertisementResponse::class.java to 67,
        Api.SubscribeBluetoothConnectionsFreeRequest::class.java to 80,
        Api.BluetoothConnectionsFreeResponse::class.java to 81,
        Api.UnsubscribeBluetoothLEAdvertisementsRequest::class.java to 87,
        Api.BluetoothLERawAdvertisementsResponse::class.java to 93,

        // Voice assistant
        Api.SubscribeVoiceAssistantRequest::class.java to 89,
        Api.VoiceAssistantRequest::class.java to 90,
        Api.VoiceAssistantResponse::class.java to 91,
        Api.VoiceAssistantEventResponse::class.java to 92,
        Api.VoiceAssistantAudio::class.java to 106,
        Api.VoiceAssistantTimerEventResponse::class.java to 115,
        Api.VoiceAssistantAnnounceRequest::class.java to 119,
        Api.VoiceAssistantAnnounceFinished::class.java to 120,
        Api.VoiceAssistantConfigurationRequest::class.java to 121,
        Api.VoiceAssistantConfigurationResponse::class.java to 122,
        Api.VoiceAssistantSetConfiguration::class.java to 123,
    )

    fun parse(messageType: Int, payload: ByteArray): MessageLite? {
        return idToParser[messageType]?.invoke(payload)
    }

    fun getMessageType(msg: MessageLite): Int {
        return classToId[msg::class.java]
            ?: throw IllegalArgumentException("Unknown message class: ${msg::class.java.name}")
    }
}
