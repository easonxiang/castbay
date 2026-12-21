package com.weenas.castbay.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastScreenPolicyTest {
    @Test
    fun immersiveOnlyWhileShowingAnActiveMirror() {
        val live = AirPlayConnectionState.Streaming
        val mirror = StreamInfo(isMirroring = true)
        assertTrue(CastScreenPolicy.immersiveMirror("mirror", live, mirror))
        for (state in AirPlayConnectionState.entries.filter { it != live }) {
            assertFalse(CastScreenPolicy.immersiveMirror("mirror", state, mirror))
        }
        for (screen in listOf("settings", "help", "about", "diagnostics")) {
            assertFalse(CastScreenPolicy.immersiveMirror(screen, live, mirror))
        }
        val otherStreams = listOf(
            StreamInfo(), StreamInfo(isAudioOnly = true), StreamInfo(isVideoPlayback = true),
            mirror.copy(isVideoPlayback = true), mirror.copy(isAudioOnly = true)
        )
        for (stream in otherStreams) {
            assertFalse(CastScreenPolicy.immersiveMirror("mirror", live, stream))
        }
    }

    @Test
    fun dlnaVideoOpensWhenTheTvIsAsleepEvenWhenOpenWhenCastingIsOff() {
        val video = StreamInfo(isVideoPlayback = true, isDlna = true)

        assertTrue(CastScreenPolicy.shouldOpen(video, screenInteractive = false, openOnCast = false))
    }

    @Test
    fun allMusicCastTypesWakeAStandbyTvAndRespectAutoOpenWhenItIsOn() {
        val airPlayMusic = StreamInfo(isAudioOnly = true)
        val dlnaMusic = StreamInfo(isAudioOnly = true, isDlna = true)

        for (music in listOf(airPlayMusic, dlnaMusic)) {
            assertTrue(CastScreenPolicy.shouldOpen(music, screenInteractive = false, openOnCast = false))
            assertTrue(CastScreenPolicy.shouldOpen(music, screenInteractive = true, openOnCast = true))
            assertFalse(CastScreenPolicy.shouldOpen(music, screenInteractive = true, openOnCast = false))
        }
    }

    @Test
    fun pictureCastsStillRespectOpenWhenCastingWhileTheTvIsOn() {
        val airPlayVideo = StreamInfo(isVideoPlayback = true)
        val dlnaVideo = StreamInfo(isVideoPlayback = true, isDlna = true)
        val mirroring = StreamInfo(isMirroring = true)
        val webCast = StreamInfo(isWebCast = true)

        for (picture in listOf(airPlayVideo, dlnaVideo, mirroring, webCast)) {
            assertTrue(CastScreenPolicy.shouldOpen(picture, screenInteractive = false, openOnCast = false))
            assertTrue(CastScreenPolicy.shouldOpen(picture, screenInteractive = true, openOnCast = true))
            assertFalse(CastScreenPolicy.shouldOpen(picture, screenInteractive = true, openOnCast = false))
        }
    }

    @Test
    fun hintIsShownForCastsWhenTheTvIsOnAndAutoOpenIsOff() {
        val video = StreamInfo(isVideoPlayback = true)
        val mirroring = StreamInfo(isMirroring = true)
        val music = StreamInfo(isAudioOnly = true)

        assertTrue(CastScreenPolicy.shouldHint(video, screenInteractive = true, openOnCast = false))
        assertTrue(CastScreenPolicy.shouldHint(mirroring, screenInteractive = true, openOnCast = false))
        assertFalse(CastScreenPolicy.shouldHint(video, screenInteractive = false, openOnCast = false))
        assertFalse(CastScreenPolicy.shouldHint(video, screenInteractive = true, openOnCast = true))
        assertTrue(CastScreenPolicy.shouldHint(music, screenInteractive = true, openOnCast = false))
        assertFalse(CastScreenPolicy.shouldHint(music, screenInteractive = true, openOnCast = true))
    }

    @Test
    fun displayCastTrackingIncludesPicturesAndMusic() {
        val video = StreamInfo(isVideoPlayback = true)
        val webCast = StreamInfo(isWebCast = true)
        val music = StreamInfo(isAudioOnly = true)

        assertTrue(CastScreenPolicy.isDisplayCast(video, screenInteractive = true))
        assertTrue(CastScreenPolicy.isDisplayCast(webCast, screenInteractive = true))
        assertTrue(CastScreenPolicy.isDisplayCast(music, screenInteractive = false))
        assertTrue(CastScreenPolicy.isDisplayCast(music, screenInteractive = true))
    }
}
