package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCastPairingStateMachineTest {
    @Test
    fun refreshKeepsLastCodeUntilSocketIsReady() {
        val machine = BrowserCastPairingStateMachine()
        val (initialGeneration, initial) = machine.beginRefresh()
        assertEquals(BrowserCastPairingState.Empty, initial)
        assertTrue(machine.publish(initialGeneration, BrowserCastPairingState.Ready("123456")))

        val (refreshGeneration, refreshing) = machine.beginRefresh()
        assertEquals(BrowserCastPairingState.Refreshing("123456"), refreshing)
        assertTrue(machine.isCurrent(refreshGeneration))

        // Registration may return a new code before its signaling WebSocket opens. The UI state
        // remains Refreshing until the receiver explicitly publishes Ready from onOpen.
        assertEquals("123456", refreshing.displayedCode)
        assertTrue(machine.publish(refreshGeneration, BrowserCastPairingState.Ready("654321")))
        assertEquals(BrowserCastPairingState.Refreshing("654321"), machine.beginRefresh().second)
    }

    @Test
    fun staleGenerationAndFailedRefreshCannotReplaceOrClearLastCode() {
        val machine = BrowserCastPairingStateMachine()
        val (first, _) = machine.beginRefresh()
        assertTrue(machine.publish(first, BrowserCastPairingState.Ready("123456")))
        val (stale, _) = machine.beginRefresh()
        val (current, refreshing) = machine.beginRefresh()
        assertEquals(BrowserCastPairingState.Refreshing("123456"), refreshing)

        assertFalse(machine.publish(stale, BrowserCastPairingState.Ready("111222")))
        assertTrue(machine.publish(current, BrowserCastPairingState.Failed("123456")))
        assertEquals("123456", BrowserCastPairingState.Failed("123456").displayedCode)
        assertEquals(BrowserCastPairingState.Refreshing("123456"), machine.beginRefresh().second)
    }

    @Test
    fun stopClearsAndInvalidatesPendingCallbacks() {
        val machine = BrowserCastPairingStateMachine()
        val (generation, _) = machine.beginRefresh()
        machine.stop()
        assertFalse(machine.publish(generation, BrowserCastPairingState.Ready("123456")))
        assertEquals(BrowserCastPairingState.Empty, machine.beginRefresh().second)
    }
}
