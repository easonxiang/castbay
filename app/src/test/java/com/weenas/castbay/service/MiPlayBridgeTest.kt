package com.weenas.castbay.service

import com.weenas.miconnect.MiPlayReceiver
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiPlayBridgeTest {
    @Test
    fun `maps DACP commands to MiPlay remote commands`() {
        assertEquals(
            MiPlayReceiver.RemoteCommand.PLAY,
            MiPlayBridge.toRemoteCommand(DacpClient.Command.PLAY, isPlaying = false)
        )
        assertEquals(
            MiPlayReceiver.RemoteCommand.PAUSE,
            MiPlayBridge.toRemoteCommand(DacpClient.Command.PAUSE, isPlaying = true)
        )
        assertEquals(
            MiPlayReceiver.RemoteCommand.PAUSE,
            MiPlayBridge.toRemoteCommand(DacpClient.Command.PLAY_PAUSE, isPlaying = true)
        )
        assertEquals(
            MiPlayReceiver.RemoteCommand.PLAY,
            MiPlayBridge.toRemoteCommand(DacpClient.Command.PLAY_PAUSE, isPlaying = false)
        )
        assertEquals(
            MiPlayReceiver.RemoteCommand.PREVIOUS,
            MiPlayBridge.toRemoteCommand(DacpClient.Command.PREVIOUS, isPlaying = true)
        )
        assertEquals(
            MiPlayReceiver.RemoteCommand.NEXT,
            MiPlayBridge.toRemoteCommand(DacpClient.Command.NEXT, isPlaying = true)
        )
    }

    @Test
    fun `preserves cover art and position for same-track metadata updates`() {
        val cover = byteArrayOf(1, 2, 3)
        val initial = NowPlaying(
            title = "Song A",
            artist = "Artist A",
            album = "Album A",
            coverArt = cover,
            durationSec = 240.0,
            positionSec = 35.0,
            positionAtMs = 1000L
        )
        val updated = MiPlayBridge.applyMetadata(
            current = initial,
            title = "Song A",
            artist = "Artist A",
            album = "Album A",
            coverArt = null,
            durationMs = 0L,
            nowElapsedMs = 2000L
        )
        assertArrayEquals(cover, updated.coverArt)
        assertEquals(240.0, updated.durationSec, 0.001)
        assertEquals(35.0, updated.positionSec, 0.001)
        assertEquals(1000L, updated.positionAtMs)
    }

    @Test
    fun `resets stale cover art and position when track changes`() {
        val initial = NowPlaying(
            title = "Song A",
            artist = "Artist A",
            album = "Album A",
            coverArt = byteArrayOf(1, 2, 3),
            durationSec = 240.0,
            positionSec = 35.0,
            positionAtMs = 1000L
        )
        val changed = MiPlayBridge.applyMetadata(
            current = initial,
            title = "Song B",
            artist = "Artist B",
            album = "Album B",
            coverArt = null,
            durationMs = 180_000L,
            nowElapsedMs = 5000L
        )
        assertNull(changed.coverArt)
        assertEquals(180.0, changed.durationSec, 0.001)
        assertEquals(0.0, changed.positionSec, 0.001)
        assertEquals(5000L, changed.positionAtMs)
    }

    @Test
    fun `applies playback position updates and clamps negative values`() {
        val base = NowPlaying(title = "Song A")
        val positioned = MiPlayBridge.applyPosition(base, positionMs = 42_500L, nowElapsedMs = 9000L)
        assertEquals(42.5, positioned.positionSec, 0.001)
        assertEquals(9000L, positioned.positionAtMs)

        val clamped = MiPlayBridge.applyPosition(base, positionMs = -500L, nowElapsedMs = 9500L)
        assertEquals(0.0, clamped.positionSec, 0.001)
    }

    @Test
    fun `arbitrates single active source across AirPlay and MiPlay`() {
        val openNoTakeover = ReceiverSettings(access = ReceiverSettings.ACCESS_OPEN, allowTakeover = false)
        assertEquals(
            AccessPolicy.Decision.ADMIT,
            AccessPolicy.decide(openNoTakeover, "miplay:10.1.1.10", null, onScreen = null, needsApproval = false)
        )
        assertEquals(
            AccessPolicy.Decision.BUSY,
            AccessPolicy.decide(openNoTakeover, "miplay:10.1.1.10", null, onScreen = "airplay-id", needsApproval = false)
        )
        assertEquals(
            AccessPolicy.Decision.BUSY,
            AccessPolicy.decide(openNoTakeover, "airplay-id", null, onScreen = "miplay:10.1.1.10", needsApproval = false)
        )

        val allowTakeover = ReceiverSettings(access = ReceiverSettings.ACCESS_OPEN, allowTakeover = true)
        assertEquals(
            AccessPolicy.Decision.ADMIT,
            AccessPolicy.decide(allowTakeover, "airplay-id", null, onScreen = "miplay:10.1.1.10", needsApproval = false)
        )

        val blocked = KnownDevice("miplay:10.1.1.10", "Phone", "MiPlay", allowed = false)
        assertEquals(
            AccessPolicy.Decision.BLOCKED,
            AccessPolicy.decide(allowTakeover, "miplay:10.1.1.10", blocked, onScreen = null, needsApproval = false)
        )
    }

    @Test
    fun `enters AirPlay audio streaming from Connecting, Discovering, or DLNA unless another source owns output`() {
        assertTrue(
            MiPlayBridge.shouldEnterAirPlayAudioStreaming(
                currentState = AirPlayConnectionState.Connecting,
                videoSourceIsDlna = false,
                miPlayReserved = false,
                desktopCasting = false,
                browserCasting = false
            )
        )
        assertTrue(
            MiPlayBridge.shouldEnterAirPlayAudioStreaming(
                currentState = AirPlayConnectionState.Discovering,
                videoSourceIsDlna = false,
                miPlayReserved = false,
                desktopCasting = false,
                browserCasting = false
            )
        )
        assertTrue(
            MiPlayBridge.shouldEnterAirPlayAudioStreaming(
                currentState = AirPlayConnectionState.Streaming,
                videoSourceIsDlna = true,
                miPlayReserved = false,
                desktopCasting = false,
                browserCasting = false
            )
        )
        assertFalse(
            MiPlayBridge.shouldEnterAirPlayAudioStreaming(
                currentState = AirPlayConnectionState.Streaming,
                videoSourceIsDlna = false,
                miPlayReserved = false,
                desktopCasting = false,
                browserCasting = false
            )
        )
        assertFalse(
            MiPlayBridge.shouldEnterAirPlayAudioStreaming(
                currentState = AirPlayConnectionState.Connecting,
                videoSourceIsDlna = false,
                miPlayReserved = true,
                desktopCasting = false,
                browserCasting = false
            )
        )
    }
}
