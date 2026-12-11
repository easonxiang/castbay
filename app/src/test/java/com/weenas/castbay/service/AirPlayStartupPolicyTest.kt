package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AirPlayStartupPolicyTest {
    @Test
    fun onlyMediaAlacWithoutScreenUsageIsMusic() {
        assertTrue(AirPlayStartupPolicy.isMusicFormat(ct = 2, usingScreen = false, isMedia = true))
        assertFalse(AirPlayStartupPolicy.isMusicFormat(ct = 8, usingScreen = true, isMedia = true))
        assertFalse(AirPlayStartupPolicy.isMusicFormat(ct = 2, usingScreen = true, isMedia = true))
        assertFalse(AirPlayStartupPolicy.isMusicFormat(ct = 2, usingScreen = false, isMedia = false))
    }

    @Test
    fun pausedMusicFallbackRequiresConnectingAlacAndNoPcm() {
        assertTrue(AirPlayStartupPolicy.shouldPromotePausedMusic(connecting = true, musicFormatSeen = true, pcmReceived = false))
        assertFalse(AirPlayStartupPolicy.shouldPromotePausedMusic(connecting = false, musicFormatSeen = true, pcmReceived = false))
        assertFalse(AirPlayStartupPolicy.shouldPromotePausedMusic(connecting = true, musicFormatSeen = false, pcmReceived = false))
        assertFalse(AirPlayStartupPolicy.shouldPromotePausedMusic(connecting = true, musicFormatSeen = true, pcmReceived = true))
        assertEquals(700L, AirPlayStartupPolicy.PAUSED_AUDIO_WAIT_MS)
    }

    @Test
    fun heartbeatOnlyShowsWaitingStatusWithoutPromotingMusic() {
        assertTrue(AirPlayStartupPolicy.shouldShowConnectedWaiting(connecting = true, audioFormatSeen = false))
        assertFalse(AirPlayStartupPolicy.shouldShowConnectedWaiting(connecting = true, audioFormatSeen = true))
        assertFalse(AirPlayStartupPolicy.shouldShowConnectedWaiting(connecting = false, audioFormatSeen = false))
        assertFalse(AirPlayStartupPolicy.shouldPromotePausedMusic(connecting = true, musicFormatSeen = false, pcmReceived = false))
    }

    @Test
    fun cachedNowPlayingCanBeFrozenWithoutLosingMetadataOrCover() {
        val cover = byteArrayOf(1, 2, 3)
        val cached = NowPlaying(
            title = "Track",
            artist = "Artist",
            album = "Album",
            coverArt = cover,
            positionSec = 42.0,
            durationSec = 180.0,
            positionAtMs = 10_000,
            playing = true
        )

        val paused = cached.paused(nowMs = 11_000)

        assertEquals("Track", paused.title)
        assertEquals("Artist", paused.artist)
        assertEquals("Album", paused.album)
        assertTrue(paused.coverArt!!.contentEquals(cover))
        assertEquals(43.0, paused.positionSec, 0.0)
        assertFalse(paused.playing)
    }
}
