package com.kai.esphome.protocol

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * ESPHome native API plaintext frame codec.
 *
 * Frame format:
 *   0x00 (preamble varuint)
 *   payload length (varuint, excludes type)
 *   message type (varuint)
 *   protobuf payload bytes
 */
object FrameCodec {

    fun encodeFrame(messageType: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(1 + 5 + 5 + payload.size)
        out.write(0x00) // preamble
        writeVarUInt(out, payload.size)
        writeVarUInt(out, messageType)
        out.write(payload)
        return out.toByteArray()
    }

    fun readFrame(input: InputStream): Frame? {
        val preamble = readVarUInt(input) ?: return null
        if (preamble != 0) return null

        val length = readVarUInt(input) ?: return null
        val messageType = readVarUInt(input) ?: return null

        val payload = if (length > 0) {
            val buf = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(buf, read, length - read)
                if (n < 0) return null
                read += n
            }
            buf
        } else {
            ByteArray(0)
        }

        return Frame(messageType, payload)
    }

    private fun writeVarUInt(out: OutputStream, value: Int) {
        var v = value
        while (v > 0x7F) {
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        out.write(v and 0x7F)
    }

    private fun readVarUInt(input: InputStream): Int? {
        var result = 0
        var bitpos = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            result = result or ((b and 0x7F) shl bitpos)
            if ((b and 0x80) == 0) return result
            bitpos += 7
            if (bitpos > 35) return null
        }
    }

    data class Frame(val messageType: Int, val payload: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Frame) return false
            return messageType == other.messageType && payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int = 31 * messageType + payload.contentHashCode()
    }
}
