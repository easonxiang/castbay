package com.weenas.castbay.miplay.media

import java.io.ByteArrayOutputStream
import com.weenas.castbay.util.Log

/** Small, bounded MPEG-TS demuxer for the MiPlay profile: PAT -> AAC-LC PMT -> PES -> raw AAC. */
internal class MpegTsAacDemuxer(private val onAacPayload: (ByteArray) -> Unit) {
    private var pmtPid = -1
    private var audioPid = -1
    private var pes: ByteArrayOutputStream? = null
    /** Remaining elementary-stream bytes from PES_packet_length; -1 means unbounded. */
    private var pesRemaining = -1
    private var adts = ByteArray(0)
    private var loggedFirstTs = false
    private var loggedPat = false
    private var loggedPmt = false
    private var loggedPes = false
    private var loggedAdts = false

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
        if (!loggedFirstTs) {
            loggedFirstTs = true
            Log.i(TAG, "MiPlay TS first packet: pid=$pid start=$start adaptation=$adaptation payloadOffset=$offset")
        }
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
                if (!loggedPat) {
                    loggedPat = true
                    Log.i(TAG, "MiPlay TS PAT selected PMT pid=$pmtPid")
                }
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
        val streams = mutableListOf<String>()
        var selectedAudioPid = -1
        while (i + 5 <= end) {
            val streamType = packet[i].toInt() and 0xff
            val pid = ((packet[i + 1].toInt() and 0x1f) shl 8) or (packet[i + 2].toInt() and 0xff)
            val infoLength = ((packet[i + 3].toInt() and 0x0f) shl 8) or (packet[i + 4].toInt() and 0xff)
            streams += "0x${streamType.toString(16)}:$pid"
            if (streamType == AAC_ADTS_STREAM_TYPE) {
                audioPid = pid
                selectedAudioPid = pid
            }
            i += 5 + infoLength
        }
        if (!loggedPmt && selectedAudioPid >= 0) {
            loggedPmt = true
            Log.i(TAG, "MiPlay TS PMT streams=${streams.joinToString(",")}; selected AAC-ADTS pid=$selectedAudioPid")
        }
    }

    private fun audioPayload(packet: ByteArray, offset: Int, start: Boolean) {
        if (start) {
            pes?.let { consumePes(it.toByteArray()) }
            pes = null
            pesRemaining = -1
            val headerSize = if (offset + 9 <= packet.size && packet[offset] == 0x00.toByte() && packet[offset + 1] == 0x00.toByte() && packet[offset + 2] == 0x01.toByte()) {
                val optionalLength = packet[offset + 8].toInt() and 0xff
                if (!loggedPes) {
                    loggedPes = true
                    val streamId = packet[offset + 3].toInt() and 0xff
                    val pesLength = ((packet[offset + 4].toInt() and 0xff) shl 8) or (packet[offset + 5].toInt() and 0xff)
                    val flags = packet[offset + 7].toInt() and 0xff
                    Log.i(TAG, "MiPlay TS first audio PES: streamId=0x${streamId.toString(16)} packetLength=$pesLength flags=0x${flags.toString(16)} optionalHeader=$optionalLength")
                }
                9 + optionalLength
            } else -1
            if (headerSize < 0 || offset + headerSize > packet.size) {
                return
            }
            val packetLength = ((packet[offset + 4].toInt() and 0xff) shl 8) or (packet[offset + 5].toInt() and 0xff)
            if (packetLength != 0) {
                pesRemaining = packetLength - 3 - (headerSize - 9)
                if (pesRemaining < 0) return
            }
            pes = ByteArrayOutputStream().also { appendPesPayload(it, packet, offset + headerSize) }
        } else {
            pes?.let {
                appendPesPayload(it, packet, offset)
            }
        }
    }

    private fun appendPesPayload(target: ByteArrayOutputStream, packet: ByteArray, offset: Int) {
        val available = packet.size - offset
        if (pesRemaining == 0) return // Ignore TS stuffing after the declared PES end.
        val count = if (pesRemaining > 0) minOf(available, pesRemaining) else available
        if (target.size() + count > MAX_PES_BYTES) throw IllegalArgumentException("AAC PES exceeded limit")
        target.write(packet, offset, count)
        if (pesRemaining > 0) pesRemaining -= count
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
            if (!loggedAdts) {
                loggedAdts = true
                val profile = ((merged[offset + 2].toInt() and 0xc0) ushr 6) + 1
                val frequencyIndex = (merged[offset + 2].toInt() ushr 2) and 0x0f
                val channelConfig = ((merged[offset + 2].toInt() and 0x01) shl 2) or ((merged[offset + 3].toInt() ushr 6) and 0x03)
                val headerHex = merged.copyOfRange(offset, offset + headerLength).joinToString("") { "%02x".format(it) }
                val rawBlocks = merged[offset + 6].toInt() and 0x03
                Log.i(TAG, "MiPlay first ADTS frame: profile=$profile frequencyIndex=$frequencyIndex channels=$channelConfig frameLength=$length headerBytes=$headerLength rawBlocks=$rawBlocks header=$headerHex")
            }
            onAacPayload(merged.copyOfRange(offset + headerLength, offset + length))
            offset += length
        }
        adts = merged.copyOfRange(offset, merged.size.coerceAtMost(offset + MAX_ADTS_FRAME))
    }

    companion object {
        private const val TAG = "CastBayMiPlay"
        const val TS_PACKET_SIZE = 188
        private const val AAC_ADTS_STREAM_TYPE = 0x0f
        private const val MAX_ADTS_FRAME = 8192
        private const val MAX_PES_BYTES = 256 * 1024
    }
}
