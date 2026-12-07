package com.weenas.castbay.miplay

import org.junit.Assert.assertEquals
import org.junit.Test

class MiPlayPlaybackStateTest {
    @Test
    fun decodesFourByteState() {
        assertEquals(true, MiPlayPlaybackState.decode(byteArrayOf(0, 0, 0, 2)))
        assertEquals(false, MiPlayPlaybackState.decode(byteArrayOf(0, 0, 0, 3)))
        assertEquals(null, MiPlayPlaybackState.decode(byteArrayOf(0, 0, 0, 0)))
    }

    @Test
    fun decodesPrefixedStatePayload() {
        assertEquals(true, MiPlayPlaybackState.decode(byteArrayOf(0, 0, 0, 0, 2)))
        assertEquals(false, MiPlayPlaybackState.decode(byteArrayOf(0, 0, 0, 0, 3)))
    }

    @Test
    fun decodesJsonStateSnapshot() {
        assertEquals(true, MiPlayPlaybackState.decode("{\"setState\":\"2\"}".toByteArray()))
        assertEquals(false, MiPlayPlaybackState.decode("{\"state\":3}".toByteArray()))
        assertEquals(null, MiPlayPlaybackState.decode("{\"state\":0}".toByteArray()))
    }

    @Test
    fun encodesStateReplyAsReservedByteAndBigEndianInteger() {
        assertEquals(listOf<Byte>(0, 0, 0, 0, 0), MiPlayPlaybackState.encode(active = false, playing = false).toList())
        assertEquals(listOf<Byte>(0, 0, 0, 0, 2), MiPlayPlaybackState.encode(active = true, playing = true).toList())
        assertEquals(listOf<Byte>(0, 0, 0, 0, 3), MiPlayPlaybackState.encode(active = true, playing = false).toList())
    }
}
