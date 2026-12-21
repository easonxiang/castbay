package com.weenas.castbay.service

import org.json.JSONObject
import org.webrtc.PeerConnection

internal object BrowserCastIcePolicy {
    fun requiresRelay(message: JSONObject): Boolean {
        return message.optString("type") == "offer" && message.optBoolean("iceRelay", false)
    }

    fun transportType(iceRelay: Boolean): PeerConnection.IceTransportsType =
        if (iceRelay) PeerConnection.IceTransportsType.RELAY else PeerConnection.IceTransportsType.ALL
}
