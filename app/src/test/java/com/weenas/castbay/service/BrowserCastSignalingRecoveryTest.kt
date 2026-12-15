package com.weenas.castbay.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.PeerConnection

class BrowserCastSignalingRecoveryTest {
    @Test
    fun `pairing socket recovery preserves an active media peer`() {
        assertTrue(BrowserCastSignalingRecovery.preservePeerDuringPairingReconnect(PeerConnection.PeerConnectionState.CONNECTED))
    }

    @Test
    fun `pairing socket recovery still ends an unconnected peer`() {
        assertFalse(BrowserCastSignalingRecovery.preservePeerDuringPairingReconnect(null))
        assertFalse(BrowserCastSignalingRecovery.preservePeerDuringPairingReconnect(PeerConnection.PeerConnectionState.CONNECTING))
        assertFalse(BrowserCastSignalingRecovery.preservePeerDuringPairingReconnect(PeerConnection.PeerConnectionState.DISCONNECTED))
        assertFalse(BrowserCastSignalingRecovery.preservePeerDuringPairingReconnect(PeerConnection.PeerConnectionState.FAILED))
    }
}
