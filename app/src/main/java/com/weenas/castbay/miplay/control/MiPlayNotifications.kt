package com.weenas.castbay.miplay.control

/** Encodings for receiver-originated MiPlay NOTIFY values. */
internal object MiPlayNotifications {
    fun scalar(tag: String, value: Int): ByteArray {
        val bytes = tag.toByteArray(Charsets.US_ASCII)
        return byteArrayOf(bytes.size.toByte()) + bytes + byteArrayOf(0x03, value.toByte())
    }

    fun boolean(tag: String, value: Boolean = true): ByteArray {
        val bytes = tag.toByteArray(Charsets.US_ASCII)
        return byteArrayOf(bytes.size.toByte()) + bytes + byteArrayOf(0x00, if (value) 0x01 else 0x00)
    }

    fun emptyMediaInfoEx(): ByteArray = byteArrayOf(
        0x0b, 0x6d, 0x65, 0x64, 0x69, 0x61, 0x49, 0x6e, 0x66, 0x6f, 0x45, 0x78,
        0x16, 0x00, 0x00, 0x00, 0x0c, 0x06, 0x6d, 0x54, 0x69, 0x74, 0x6c, 0x65,
        0x14, 0x00, 0x00, 0x00, 0x00
    )
}
