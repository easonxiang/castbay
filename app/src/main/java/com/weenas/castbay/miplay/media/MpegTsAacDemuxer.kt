package com.weenas.castbay.miplay.media

import java.io.ByteArrayOutputStream

/** Small, bounded MPEG-TS demuxer for the MiPlay profile: PAT -> AAC-LC PMT -> PES -> ADTS. */
internal class MpegTsAacDemuxer(private val onAdtsFrame: (ByteArray) -> Unit) {
    private var pmtPid = -1
    private var audioPid = -1
    private var pes: ByteArrayOutputStream? = null
    private var adts = ByteArray(0)

    fun consume(packet: ByteArray) {
        require(packet.size == TS_PACKET_SIZE && packet[0] == 0x47.toByte()) { "Invalid MPEG-TS packet" }
        val b1 = packet[1].toInt() and 0xff
        val b2 = packet[2].toInt() and 0xff
        val b3 = packet[3].toInt() and 0xff
        require(b1 and 0x80 == 0) { "MPEG-TS transport error" }
        val start = b1 and 0x40 != 0
        val pid = ((b1 and 0x1f) shl 8) or b2
        val adaptation = (b3 ushr 4) and 0x3
        if (adaptation == 0 || adaptation == 2) return
        var offset = 4
        if (adaptation == 3) {
            val length = packet[offset].toInt() and 0xff
            offset += length + 1
        }
        if (offset >= TS_PACKET_SIZE) return
        when (pid) {
            0 -> if (start) parsePat(packet, offset)
            pmtPid -> if (start) parsePmt(packet, offset)
            audioPid -> audioPayload(packet, offset, start)
        }
    }

    private fun parsePat(packet: ByteArray, payloadOffset: Int) {
        val offset = payloadOffset + 1 + (packet[payloadOffset].toInt() and 0xff)
        if (offset + 12 > packet.size || packet[offset] != 0x00.toByte()) return
        val sectionLength = ((packet[offset + 1].toInt() and 0x0f) shl 8) or (packet[offset + 2].toInt() and 0xff)
        val end = minOf(offset + 3 + sectionLength - 4, packet.size)
        var i = offset + 8
        while (i + 4 <= end) {
            val program = ((packet[i].toInt() and 0xff) shl 8) or (packet[i + 1].toInt() and 0xff)
            if (program != 0) {
                pmtPid = ((packet[i + 2].toInt() and 0x1f) shl 8) or (packet[i + 3].toInt() and 0xff)
                return
            }
            i += 4
        }
    }

    private fun parsePmt(packet: ByteArray, payloadOffset: Int) {
        val offset = payloadOffset + 1 + (packet[payloadOffset].toInt() and 0xff)
        if (offset + 12 > packet.size || packet[offset] != 0x02.toByte()) return
        val sectionLength = ((packet[offset + 1].toInt() and 0x0f) shl 8) or (packet[offset + 2].toInt() and 0xff)
        val end = minOf(offset + 3 + sectionLength - 4, packet.size)
        val programInfo = ((packet[offset + 10].toInt() and 0x0f) shl 8) or (packet[offset + 11].toInt() and 0xff)
        var i = offset + 12 + programInfo
        while (i + 5 <= end) {
            val streamType = packet[i].toInt() and 0xff
            val pid = ((packet[i + 1].toInt() and 0x1f) shl 8) or (packet[i + 2].toInt() and 0xff)
            val infoLength = ((packet[i + 3].toInt() and 0x0f) shl 8) or (packet[i + 4].toInt() and 0xff)
            if (streamType == AAC_ADTS_STREAM_TYPE) {
                audioPid = pid
                return
            }
            i += 5 + infoLength
        }
    }

    private fun audioPayload(packet: ByteArray, offset: Int, start: Boolean) {
        if (start) {
            pes?.let { consumePes(it.toByteArray()) }
            val headerSize = if (offset + 9 <= packet.size && packet[offset] == 0x00.toByte() && packet[offset + 1] == 0x00.toByte() && packet[offset + 2] == 0x01.toByte()) {
                val optionalLength = packet[offset + 8].toInt() and 0xff
                9 + optionalLength
            } else -1
            if (headerSize < 0 || offset + headerSize > packet.size) {
                pes = null
                return
            }
            pes = ByteArrayOutputStream().also { it.write(packet, offset + headerSize, packet.size - offset - headerSize) }
        } else {
            pes?.let {
                if (it.size() + packet.size - offset > MAX_PES_BYTES) throw IllegalArgumentException("AAC PES exceeded limit")
                it.write(packet, offset, packet.size - offset)
            }
        }
    }

    private fun consumePes(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val merged = ByteArray(adts.size + bytes.size)
        adts.copyInto(merged)
        bytes.copyInto(merged, adts.size)
        var offset = 0
        while (offset + 7 <= merged.size) {
            if ((merged[offset].toInt() and 0xff) != 0xff || (merged[offset + 1].toInt() and 0xf6) != 0xf0) {
                offset++
                continue
            }
            val length = ((merged[offset + 3].toInt() and 0x03) shl 11) or
                ((merged[offset + 4].toInt() and 0xff) shl 3) or ((merged[offset + 5].toInt() and 0xe0) ushr 5)
            val headerLength = if (merged[offset + 1].toInt() and 1 != 0) 7 else 9
            if (length < headerLength || length > MAX_ADTS_FRAME) {
                offset++
                continue
            }
            if (offset + length > merged.size) break
            onAdtsFrame(merged.copyOfRange(offset, offset + length))
            offset += length
        }
        adts = merged.copyOfRange(offset, merged.size.coerceAtMost(offset + MAX_ADTS_FRAME))
    }

    companion object {
        const val TS_PACKET_SIZE = 188
        private const val AAC_ADTS_STREAM_TYPE = 0x0f
        private const val MAX_ADTS_FRAME = 8192
        private const val MAX_PES_BYTES = 256 * 1024
    }
}
