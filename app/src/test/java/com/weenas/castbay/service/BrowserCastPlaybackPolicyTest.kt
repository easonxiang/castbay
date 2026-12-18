package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCastPlaybackPolicyTest {
    @Test
    fun firstFrameStartsOnceAndStopAllowsNextCast() {
        val gate = BrowserCastPlaybackGate()

        val firstGeneration = gate.onFrame()
        assertNotNull(firstGeneration)
        assertNull(gate.onFrame())
        assertTrue(gate.isCurrent(firstGeneration!!))

        gate.stop()
        assertFalse(gate.isCurrent(firstGeneration))
        val nextGeneration = gate.onFrame()
        assertNotNull(nextGeneration)
        assertFalse(gate.isCurrent(firstGeneration))
        assertTrue(gate.isCurrent(nextGeneration!!))
    }

    @Test
    fun nearSixteenByNineFillsAndOtherRatiosFit() {
        assertEquals(BrowserCastScaleMode.FILL, BrowserCastScaleMode.forFrame(1920, 1080))
        assertEquals(BrowserCastScaleMode.FILL, BrowserCastScaleMode.forFrame(1600, 900))
        assertEquals(BrowserCastScaleMode.FIT, BrowserCastScaleMode.forFrame(4, 3))
        assertEquals(BrowserCastScaleMode.FIT, BrowserCastScaleMode.forFrame(9, 16))
        assertEquals(BrowserCastScaleMode.FIT, BrowserCastScaleMode.forFrame(0, 0))
    }
}
