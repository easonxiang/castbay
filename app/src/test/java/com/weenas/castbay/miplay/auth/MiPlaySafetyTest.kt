package com.weenas.castbay.miplay.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class MiPlaySafetyTest {
    @Test fun legacyChallengeUsesTheDocumentedPublicKey() {
        assertEquals("3bc94de4f054fc1c5bfcc839ec4c66774bf8d3bc", MiPlaySafety.legacyResponse("123456789012345"))
    }

    @Test fun authKeyMatchesBothDocumentedEndpointVectors() {
        assertEquals("935b8b69b84f0e21402eab9b3bf78e04", MiPlaySafety.deriveAuthKey("127.0.0.1", 8899, "127.0.0.1", 54321))
        assertEquals("a565e5251cce7d9995e34b18bb656c33", MiPlaySafety.deriveAuthKey("192.168.10.7", 8899, "192.168.10.20", 43720))
    }

    @Test fun safetyCipherChainsAndChecksIntegrity() {
        val initial = "0123456789abcdef".toByteArray()
        val sender = MiPlaySafety.CipherChain("0123456789abcdef0123456789abcdef", initial)
        val receiver = MiPlaySafety.CipherChain("0123456789abcdef0123456789abcdef", initial)
        val message = "serialized safety payload".toByteArray()
        val encrypted = sender.encrypt(message)
        val damaged = encrypted.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertEquals(null, receiver.decrypt(damaged))
        assertArrayEquals(message, receiver.decrypt(encrypted))
        assertArrayEquals(message, receiver.decrypt(sender.encrypt(message)))
    }

    @Test fun emptyAcknowledgementStillAdvancesTheCipherChain() {
        val iv = "0123456789abcdef".toByteArray()
        val sender = MiPlaySafety.CipherChain("0123456789abcdef0123456789abcdef", iv)
        val receiver = MiPlaySafety.CipherChain("0123456789abcdef0123456789abcdef", iv)
        assertArrayEquals(byteArrayOf(), receiver.decrypt(sender.encrypt(byteArrayOf())))
        val message = "next message".toByteArray()
        assertArrayEquals(message, receiver.decrypt(sender.encrypt(message)))
    }

    @Test fun safetyEnvelopeRoundTrips() {
        val encoded = MiPlaySafety.envelope("cmd", "{}".toByteArray())
        val parsed = MiPlaySafety.parseEnvelope(encoded, "cmd")
        assertNotNull(parsed)
        assertEquals("{}", String(parsed!!.second))
    }
}
