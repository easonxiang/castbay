package com.weenas.castbay.service

import org.webrtc.PeerConnection

internal object BrowserCastSignalingRecovery {
    fun preservePeerDuringPairingReconnect(state: PeerConnection.PeerConnectionState?): Boolean =
        state == PeerConnection.PeerConnectionState.CONNECTED
}
