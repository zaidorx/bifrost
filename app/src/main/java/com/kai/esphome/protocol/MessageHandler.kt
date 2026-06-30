package com.kai.esphome.protocol

import com.google.protobuf.MessageLite

/**
 * Interface for handling decoded ESPHome API messages.
 */
interface MessageHandler {
    fun handleMessage(msg: MessageLite): List<MessageLite>
}
