package com.weenas.castbay.miplay.control

import java.io.InputStream

/** MiPlay control frame. The 9-byte header is deliberately separate from encrypted payloads. */
data class MiPlayFrame(val command: Int, val sequence: Int, val payload: ByteArray) {
    fun encode(): ByteArray = ByteArray(HEADER_SIZE + payload.size).also { out ->
        out[0] = MAGIC
        out[1] = (command ushr 8).toByte()
        out[2] = command.toByte()
        out[3] = (sequence ushr 8).toByte()
        out[4] = sequence.toByte()
        putInt(out, 5, payload.size)
        payload.copyInto(out, HEADER_SIZE)
    }

    companion object {
        const val HEADER_SIZE = 9
        const val MAX_PAYLOAD = 4 * 1024 * 1024
        private const val MAGIC: Byte = 0x24

        /** Blocking convenience reader. For sockets with a read timeout, use [MiPlayFrameReader]. */
        fun read(input: InputStream): MiPlayFrame? = MiPlayFrameReader(input).readNext()

        internal fun readU16(bytes: ByteArray, offset: Int) =
            ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

        internal fun readInt(bytes: ByteArray, offset: Int) =
            ((bytes[offset].toInt() and 0xff) shl 24) or ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or (bytes[offset + 3].toInt() and 0xff)

        internal fun putInt(out: ByteArray, offset: Int, value: Int) {
            out[offset] = (value ushr 24).toByte()
            out[offset + 1] = (value ushr 16).toByte()
            out[offset + 2] = (value ushr 8).toByte()
            out[offset + 3] = value.toByte()
        }
    }
}
/** Incremental parser that preserves partial header/payload bytes across SocketTimeoutException. */
class MiPlayFrameReader(private val input: InputStream) {
    private var header = ByteArray(MiPlayFrame.HEADER_SIZE)
    private var headerSize = 0
    private var payload = ByteArray(0)
    private var payloadSize = 0

    fun readNext(): MiPlayFrame? {
        while (headerSize < MiPlayFrame.HEADER_SIZE) {
            val count = input.read(header, headerSize, MiPlayFrame.HEADER_SIZE - headerSize)
            if (count < 0) {
                if (headerSize == 0) return null
                throw java.io.EOFException("Truncated MiPlay control header")
            }
            headerSize += count
        }
        if (payloadSize == 0 && payload.isEmpty()) {
            require(header[0] == 0x24.toByte()) { "Invalid control frame magic" }
            val length = MiPlayFrame.readInt(header, 5)
            require(length in 0..MiPlayFrame.MAX_PAYLOAD) { "Invalid control payload length: $length" }
            payload = ByteArray(length)
        }
        while (payloadSize < payload.size) {
            val count = input.read(payload, payloadSize, payload.size - payloadSize)
            if (count < 0) throw java.io.EOFException("Truncated MiPlay control payload")
            payloadSize += count
        }
        val frame = MiPlayFrame(MiPlayFrame.readU16(header, 1), MiPlayFrame.readU16(header, 3), payload)
        header = ByteArray(MiPlayFrame.HEADER_SIZE)
        headerSize = 0
        payload = ByteArray(0)
        payloadSize = 0
        return frame
    }
}
