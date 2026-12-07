package com.weenas.castbay.miplay.control

import java.io.ByteArrayInputStream
import java.net.SocketTimeoutException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class MiPlayFrameTest {
    @Test fun frameHeaderAndPayloadRoundTrip() {
        val expected = MiPlayFrame(0x1234, 0xabcd, byteArrayOf(0, 1, 2, -1))
        val actual = MiPlayFrame.read(ByteArrayInputStream(expected.encode()))
        assertEquals(expected.command, actual?.command)
        assertEquals(expected.sequence, actual?.sequence)
        assertArrayEquals(expected.payload, actual?.payload)
    }

    @Test fun partialFrameSurvivesSocketReadTimeout() {
        val expected = MiPlayFrame(0x22, 7, "payload".toByteArray())
        val encoded = expected.encode()
        val input = object : ByteArrayInputStream(encoded) {
            private var threw = false
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!threw && pos >= 4) {
                    threw = true
                    throw SocketTimeoutException("synthetic gap")
                }
                return super.read(b, off, minOf(len, if (!threw) 4 - pos else len))
            }
        }
        val reader = MiPlayFrameReader(input)
        try {
            reader.readNext()
            throw AssertionError("expected a socket timeout")
        } catch (_: SocketTimeoutException) {
            // The parser retains the first four header bytes for the next poll.
        }
        val actual = reader.readNext()
        assertEquals(expected.command, actual?.command)
        assertEquals(expected.sequence, actual?.sequence)
        assertArrayEquals(expected.payload, actual?.payload)
    }

    @Test fun emptyAcknowledgementHasNoPayload() {
        val expected = MiPlayFrame(0x0005, 1, byteArrayOf())
        val actual = MiPlayFrame.read(ByteArrayInputStream(expected.encode()))
        assertArrayEquals(expected.payload, actual?.payload)
    }
}
