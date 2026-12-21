package com.weenas.castbay.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AirPlayDiscoveryVerificationTest {
    @Test
    fun candidateMustMatchServiceNameAndType() {
        assertTrue(
            AirPlayDiscoveryVerification.matchesCandidate(
                "Living Room", "_airplay._tcp", "living room", "_AIRPLAY._TCP."
            )
        )
        assertFalse(
            AirPlayDiscoveryVerification.matchesCandidate(
                "Living Room", "_airplay._tcp", "Other TV", "_airplay._tcp"
            )
        )
        assertFalse(
            AirPlayDiscoveryVerification.matchesCandidate(
                "Living Room", "_airplay._tcp", "Living Room", "_raop._tcp"
            )
        )
    }

    @Test
    fun resolvedServiceMustAlsoMatchPort() {
        assertTrue(
            AirPlayDiscoveryVerification.matchesResolved(
                "Living Room", "_raop._tcp", 7000, "Living Room", "_raop._tcp.", 7000
            )
        )
        assertFalse(
            AirPlayDiscoveryVerification.matchesResolved(
                "Living Room", "_raop._tcp", 7000, "Living Room", "_raop._tcp", 7001
            )
        )
    }
}
