package com.kai.esphome.feature.camera

import kotlin.random.Random

/**
 * Packetizes H.264 NAL units into RTP packets per RFC 6184.
 * Supports single NAL unit packets and FU-A fragmentation.
 */
class RtpPacketizer(
    private val ssrc: Int = Random.nextInt(),
    private val payloadType: Int = 96,
    private val maxPacketSize: Int = 1400,
) {
    private var sequenceNumber: Int = Random.nextInt(0, 65536)
    private var firstTimestampUs: Long = -1L

    /** Convert absolute microsecond timestamp to RTP 90kHz clock (unsigned 32-bit). */
    private fun toRtpTimestamp(timestampUs: Long): Int {
        if (firstTimestampUs < 0) firstTimestampUs = timestampUs
        val relativeUs = timestampUs - firstTimestampUs
        // 90kHz clock, masked to 32-bit unsigned (natural RTP wrap at ~13.3 hours)
        return ((relativeUs * 90000L / 1_000_000L) and 0xFFFFFFFFL).toInt()
    }

    /** Packetize a single NAL unit (without start code prefix). */
    fun packetize(nalUnit: ByteArray, timestampUs: Long, isLastNalInFrame: Boolean): List<ByteArray> {
        val rtpTimestamp = toRtpTimestamp(timestampUs)

        return if (nalUnit.size <= maxPacketSize) {
            // Single NAL unit packet
            val marker = isLastNalInFrame
            listOf(buildRtpPacket(rtpTimestamp, marker, nalUnit))
        } else {
            // FU-A fragmentation
            fragmentFuA(nalUnit, rtpTimestamp, isLastNalInFrame)
        }
    }

    /** Packetize SPS + PPS as STAP-A (type 24). */
    fun packetizeStapA(sps: ByteArray, pps: ByteArray, timestampUs: Long): List<ByteArray> {
        val rtpTimestamp = toRtpTimestamp(timestampUs)
        // STAP-A: indicator byte + (size16 + nalu) + (size16 + nalu)
        val stapSize = 1 + 2 + sps.size + 2 + pps.size
        if (stapSize <= maxPacketSize) {
            val payload = ByteArray(stapSize)
            // STAP-A indicator: NRI from SPS | type=24
            payload[0] = ((sps[0].toInt() and 0xE0) or 24).toByte()
            var offset = 1
            // SPS size + data
            payload[offset++] = (sps.size shr 8).toByte()
            payload[offset++] = (sps.size and 0xFF).toByte()
            System.arraycopy(sps, 0, payload, offset, sps.size)
            offset += sps.size
            // PPS size + data
            payload[offset++] = (pps.size shr 8).toByte()
            payload[offset++] = (pps.size and 0xFF).toByte()
            System.arraycopy(pps, 0, payload, offset, pps.size)
            return listOf(buildRtpPacket(rtpTimestamp, false, payload))
        } else {
            // Send separately
            return listOf(
                buildRtpPacket(rtpTimestamp, false, sps),
                buildRtpPacket(rtpTimestamp, false, pps),
            )
        }
    }

    private fun fragmentFuA(
        nalUnit: ByteArray,
        rtpTimestamp: Int,
        isLastNalInFrame: Boolean,
    ): List<ByteArray> {
        val nalHeader = nalUnit[0].toInt()
        val nalType = nalHeader and 0x1F
        val nri = nalHeader and 0xE0
        // FU indicator: NRI bits | type=28 (FU-A)
        val fuIndicator = (nri or 28).toByte()
        val packets = mutableListOf<ByteArray>()
        var offset = 1 // skip NAL header byte
        val fragMaxSize = maxPacketSize - 2 // 2 bytes for FU indicator + FU header

        while (offset < nalUnit.size) {
            val remaining = nalUnit.size - offset
            val fragSize = remaining.coerceAtMost(fragMaxSize)
            val isStart = offset == 1
            val isEnd = offset + fragSize >= nalUnit.size

            // FU header: S | E | R(0) | type
            val fuHeader = ((if (isStart) 0x80 else 0) or
                    (if (isEnd) 0x40 else 0) or
                    nalType).toByte()

            val payload = ByteArray(2 + fragSize)
            payload[0] = fuIndicator
            payload[1] = fuHeader
            System.arraycopy(nalUnit, offset, payload, 2, fragSize)

            val marker = isEnd && isLastNalInFrame
            packets.add(buildRtpPacket(rtpTimestamp, marker, payload))
            offset += fragSize
        }
        return packets
    }

    private fun buildRtpPacket(timestamp: Int, marker: Boolean, payload: ByteArray): ByteArray {
        val packet = ByteArray(12 + payload.size)
        // V=2, P=0, X=0, CC=0
        packet[0] = 0x80.toByte()
        // M + PT
        packet[1] = ((if (marker) 0x80 else 0) or payloadType).toByte()
        // Sequence number
        val seq = sequenceNumber++ and 0xFFFF
        packet[2] = (seq shr 8).toByte()
        packet[3] = (seq and 0xFF).toByte()
        // Timestamp
        packet[4] = (timestamp ushr 24).toByte()
        packet[5] = (timestamp ushr 16).toByte()
        packet[6] = (timestamp ushr 8).toByte()
        packet[7] = timestamp.toByte()
        // SSRC
        packet[8] = (ssrc ushr 24).toByte()
        packet[9] = (ssrc ushr 16).toByte()
        packet[10] = (ssrc ushr 8).toByte()
        packet[11] = ssrc.toByte()
        // Payload
        System.arraycopy(payload, 0, packet, 12, payload.size)
        return packet
    }
}
