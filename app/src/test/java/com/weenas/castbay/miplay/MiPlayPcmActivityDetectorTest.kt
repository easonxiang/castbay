package com.weenas.castbay.miplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MiPlayPcmActivityDetectorTest {
    private val detector = MiPlayPcmActivityDetector()
    private val audible = pcmSample(4_096)
    private val silence = ByteArray(256)

    @Test
    fun `startup silence does not report a pause`() {
        assertNull(detector.onPcm(silence, 1_000, currentlyPlaying = true))
        assertNull(detector.onPcm(silence, 4_000, currentlyPlaying = true))
    }

    @Test
    fun `sustained audio resumes after paused silence`() {
        assertNull(detector.onPcm(audible, 1_000, currentlyPlaying = false))
        assertEquals(MiPlayPcmActivityDetector.Transition.PLAYING,
            detector.onPcm(audible, 1_750, currentlyPlaying = false))
    }

    @Test
    fun `sustained silence pauses after audio has played`() {
        assertNull(detector.onPcm(audible, 1_000, currentlyPlaying = true))
        assertNull(detector.onPcm(silence, 2_000, currentlyPlaying = true))
        assertEquals(MiPlayPcmActivityDetector.Transition.PAUSED,
            detector.onPcm(silence, 4_000, currentlyPlaying = true))
    }

    @Test
    fun `short silence does not interrupt playback`() {
        detector.onPcm(audible, 1_000, currentlyPlaying = true)
        detector.onPcm(silence, 2_000, currentlyPlaying = true)
        assertNull(detector.onPcm(audible, 2_500, currentlyPlaying = true))
    }

    private fun pcmSample(sample: Int): ByteArray = ByteArray(256).also { pcm ->
        for (offset in pcm.indices step 2) {
            pcm[offset] = sample.toByte()
            pcm[offset + 1] = (sample shr 8).toByte()
        }
    }
}
