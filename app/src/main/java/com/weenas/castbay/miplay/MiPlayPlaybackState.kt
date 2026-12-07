package com.weenas.castbay.miplay

import org.json.JSONObject

/** Decodes state snapshots carried by MiPlay control commands. */
internal object MiPlayPlaybackState {
    /** MiPlay state 2 means playing, 3 means paused; unknown/idle states return null. */
    fun decode(payload: ByteArray): Boolean? {
        val state = when {
            payload.size == 4 -> payload.readInt(0)
            payload.size >= 5 && payload[0] == 0.toByte() -> payload.readInt(1)
            else -> decodeJson(payload) ?: return null
        }
        return when (state) {
            2 -> true
            3 -> false
            else -> null
        }
    }

    /** Binary payload used by GET_STATE acknowledgements: reserved byte + 32-bit state. */
    fun encode(active: Boolean, playing: Boolean): ByteArray {
        val state = when {
            !active -> 0
            playing -> 2
            else -> 3
        }
        return byteArrayOf(0, 0, 0, 0, state.toByte())
    }

    private fun decodeJson(payload: ByteArray): Int? = runCatching {
        val json = JSONObject(String(payload, Charsets.UTF_8))
        listOf("setState", "state", "mediaState", "playState")
            .firstNotNullOfOrNull { key -> json.opt(key)?.toString()?.trim()?.toIntOrNull() }
    }.getOrNull()

    private fun ByteArray.readInt(offset: Int): Int =
        ((this[offset].toInt() and 0xff) shl 24) or
            ((this[offset + 1].toInt() and 0xff) shl 16) or
            ((this[offset + 2].toInt() and 0xff) shl 8) or
            (this[offset + 3].toInt() and 0xff)
}
