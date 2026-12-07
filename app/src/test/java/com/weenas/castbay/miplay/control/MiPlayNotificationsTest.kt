package com.weenas.castbay.miplay.control

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class MiPlayNotificationsTest {
    @Test
    fun reverseTrackControlsUseBooleanNotifyValues() {
        assertArrayEquals("\u0008key-next\u0000\u0001".toByteArray(Charsets.US_ASCII), MiPlayNotifications.boolean("key-next"))
        assertArrayEquals("\u0008key-prev\u0000\u0001".toByteArray(Charsets.US_ASCII), MiPlayNotifications.boolean("key-prev"))
        assertArrayEquals("\u0009key-pause\u0000\u0001".toByteArray(Charsets.US_ASCII), MiPlayNotifications.boolean("key-pause"))
    }

    @Test
    fun startupValuesAndMediaInfoExMatchTheWireFormat() {
        assertArrayEquals(byteArrayOf(0x04, 0x6d, 0x6f, 0x64, 0x65, 0x03, 0x02), MiPlayNotifications.scalar("mode", 2))
        assertArrayEquals(byteArrayOf(0x05, 0x73, 0x74, 0x61, 0x74, 0x65, 0x03, 0x00), MiPlayNotifications.scalar("state", 0))
        assertArrayEquals(
            byteArrayOf(
                0x0b, 0x6d, 0x65, 0x64, 0x69, 0x61, 0x49, 0x6e, 0x66, 0x6f, 0x45, 0x78,
                0x16, 0x00, 0x00, 0x00, 0x0c, 0x06, 0x6d, 0x54, 0x69, 0x74, 0x6c, 0x65,
                0x14, 0x00, 0x00, 0x00, 0x00
            ),
            MiPlayNotifications.emptyMediaInfoEx()
        )
    }
}
