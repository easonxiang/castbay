package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import org.webrtc.PeerConnection

class BrowserCastIcePolicyTest {
    @Test
    fun `relay offer requests relay transport`() {
        assertTrue(BrowserCastIcePolicy.requiresRelay(JSONObject("""{"type":"offer","iceRelay":true}""")))
        assertEquals(PeerConnection.IceTransportsType.RELAY, BrowserCastIcePolicy.transportType(true))
    }

    @Test
    fun `relay ice restart offer requests relay transport`() {
        assertTrue(BrowserCastIcePolicy.requiresRelay(JSONObject("""{"type":"offer","iceRestart":true,"iceRelay":true}""")))
        assertEquals(PeerConnection.IceTransportsType.RELAY, BrowserCastIcePolicy.transportType(true))
    }

    @Test
    fun `missing relay flag keeps normal transport policy`() {
        assertFalse(BrowserCastIcePolicy.requiresRelay(JSONObject("""{"type":"offer"}""")))
        assertEquals(PeerConnection.IceTransportsType.ALL, BrowserCastIcePolicy.transportType(false))
    }

    @Test
    fun `non offer messages do not change transport policy`() {
        assertFalse(BrowserCastIcePolicy.requiresRelay(JSONObject("""{"type":"candidate","iceRelay":true}""")))
    }
}
