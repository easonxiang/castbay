package com.weenas.castbay.miplay.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class MpegTsAacDemuxerTest {
    @Test fun extractsRawAacFromPatPmtAndPes() {
        val frames = mutableListOf<ByteArray>()
        val demuxer = MpegTsAacDemuxer(frames::add)
        demuxer.consume(tsPacket(pid = 0, start = true, payload = byteArrayOf(0) + pat()))
        demuxer.consume(tsPacket(pid = 0x100, start = true, payload = byteArrayOf(0) + pmt()))
        val payload = byteArrayOf(1, 2, 3)
        val frame = byteArrayOf(0xff.toByte(), 0xf1.toByte(), 0x50, 0x80.toByte(), 0x01, 0x40, 0x00) + payload
        demuxer.consume(tsPacket(pid = 0x101, start = true, payload = pes(frame)))
        demuxer.consume(tsPacket(pid = 0x101, start = true, payload = pes(byteArrayOf())))
        assertEquals(1, frames.size)
        assertArrayEquals(payload, frames.single())
    }

    private fun pat() = byteArrayOf(
        0x00, 0xb0.toByte(), 0x0d, 0x00, 0x01, 0xc1.toByte(), 0x00, 0x00,
        0x00, 0x01, 0xe1.toByte(), 0x00, 0, 0, 0, 0
    )

    private fun pmt() = byteArrayOf(
        0x02, 0xb0.toByte(), 0x12, 0x00, 0x01, 0xc1.toByte(), 0x00, 0x00,
        0xe1.toByte(), 0x01, 0xf0.toByte(), 0x00, 0x0f, 0xe1.toByte(), 0x01,
        0xf0.toByte(), 0x00, 0, 0, 0, 0
    )

    private fun pes(payload: ByteArray) = byteArrayOf(
        0, 0, 1, 0xc0.toByte(), ((payload.size + 3) ushr 8).toByte(), (payload.size + 3).toByte(), 0x80.toByte(), 0, 0
    ) + payload

    private fun tsPacket(pid: Int, start: Boolean, payload: ByteArray): ByteArray =
        ByteArray(MpegTsAacDemuxer.TS_PACKET_SIZE) { 0xff.toByte() }.also { packet ->
            packet[0] = 0x47
            packet[1] = (((pid ushr 8) and 0x1f) or (if (start) 0x40 else 0)).toByte()
            packet[2] = pid.toByte()
            packet[3] = 0x10
            payload.copyInto(packet, 4, endIndex = minOf(payload.size, packet.size - 4))
        }
}
