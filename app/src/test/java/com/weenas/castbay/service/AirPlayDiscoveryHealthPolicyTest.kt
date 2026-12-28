package com.weenas.castbay.service

import com.weenas.castbay.service.AirPlayDiscoveryHealthPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class AirPlayDiscoveryHealthPolicyTest {
    @Test
    fun healthyChecksTakeNoActionAndKeepCounterAtZero() {
        val policy = AirPlayDiscoveryHealthPolicy()

        assertEquals(Action.NONE, policy.onPassed())
        assertEquals(0, policy.consecutiveFailures)
        assertEquals(Action.NONE, policy.onPassed())
        assertEquals(0, policy.consecutiveFailures)
    }

    @Test
    fun firstFailureReregistersNsdAndConsecutiveFailuresFallBackToBuiltInResponder() {
        val policy = AirPlayDiscoveryHealthPolicy()

        assertEquals(Action.REREGISTER_NSD, policy.onFailed())
        assertEquals(1, policy.consecutiveFailures)

        assertEquals(Action.FALLBACK_OWN_RESPONDER, policy.onFailed())
        assertEquals(2, policy.consecutiveFailures)

        assertEquals(Action.FALLBACK_OWN_RESPONDER, policy.onFailed())
        assertEquals(3, policy.consecutiveFailures)
    }

    @Test
    fun passingAfterSingleFailureResetsRecoveryBackToReregister() {
        val policy = AirPlayDiscoveryHealthPolicy()

        assertEquals(Action.REREGISTER_NSD, policy.onFailed())
        assertEquals(1, policy.consecutiveFailures)

        assertEquals(Action.NONE, policy.onPassed())
        assertEquals(0, policy.consecutiveFailures)

        assertEquals(Action.REREGISTER_NSD, policy.onFailed())
        assertEquals(1, policy.consecutiveFailures)
    }
}
