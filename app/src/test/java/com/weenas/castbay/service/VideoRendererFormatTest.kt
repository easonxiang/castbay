package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoRendererFormatTest {
    @Test
    fun operatingRateKeeps120When1080pSupports120Plus() {
        val rate = VideoRenderer.resolveOperatingRateHz(1920, 1080) { _, _ -> 240.0 }
        assertEquals(120, rate)
    }

    @Test
    fun operatingRateCaps4k60At60() {
        val rate = VideoRenderer.resolveOperatingRateHz(3840, 2160) { _, _ -> 60.0 }
        assertEquals(60, rate)
    }

    @Test
    fun operatingRateCaps4k30At30() {
        val rate = VideoRenderer.resolveOperatingRateHz(3840, 2160) { _, _ -> 30.0 }
        assertEquals(30, rate)
    }

    @Test
    fun operatingRateClampsLowUpperBoundToMinimum30() {
        val rate = VideoRenderer.resolveOperatingRateHz(3840, 2160) { _, _ -> 24.0 }
        assertEquals(VideoRenderer.MIN_OPERATING_RATE_HZ, rate)
    }

    @Test
    fun operatingRateFallsBackTo60WhenCapabilitiesNullOrThrow() {
        assertEquals(
            VideoRenderer.CONSERVATIVE_OPERATING_RATE_HZ,
            VideoRenderer.resolveOperatingRateHz(3840, 2160) { _, _ -> null }
        )
        assertEquals(
            VideoRenderer.CONSERVATIVE_OPERATING_RATE_HZ,
            VideoRenderer.resolveOperatingRateHz(3840, 2160) { _, _ ->
                throw IllegalArgumentException("unsupported size")
            }
        )
        assertEquals(
            VideoRenderer.CONSERVATIVE_OPERATING_RATE_HZ,
            VideoRenderer.resolveOperatingRateHz(0, 2160) { _, _ -> 120.0 }
        )
    }

    @Test
    fun watchdogTriggersOnlyWhenLowLatencyCodecFedKeyFrameWithZeroOutput() {
        assertTrue(
            VideoRenderer.shouldTriggerNoOutputFallback(
                isCurrentCodec = true,
                codecLowLatency = true,
                lowLatencyRefused = false,
                keyFrameFed = true,
                outputFormatSeen = false,
                renderedFrames = 0L
            )
        )
    }

    @Test
    fun watchdogIgnoresStaleCodecAndCancelledOrAlreadyRefusedStates() {
        assertFalse(
            VideoRenderer.shouldTriggerNoOutputFallback(
                isCurrentCodec = false,
                codecLowLatency = true,
                lowLatencyRefused = false,
                keyFrameFed = true,
                outputFormatSeen = false,
                renderedFrames = 0L
            )
        )
        assertFalse(
            VideoRenderer.shouldTriggerNoOutputFallback(
                isCurrentCodec = true,
                codecLowLatency = false,
                lowLatencyRefused = false,
                keyFrameFed = true,
                outputFormatSeen = false,
                renderedFrames = 0L
            )
        )
        assertFalse(
            VideoRenderer.shouldTriggerNoOutputFallback(
                isCurrentCodec = true,
                codecLowLatency = true,
                lowLatencyRefused = true,
                keyFrameFed = true,
                outputFormatSeen = false,
                renderedFrames = 0L
            )
        )
        assertFalse(
            VideoRenderer.shouldTriggerNoOutputFallback(
                isCurrentCodec = true,
                codecLowLatency = true,
                lowLatencyRefused = false,
                keyFrameFed = false,
                outputFormatSeen = false,
                renderedFrames = 0L
            )
        )
        assertFalse(
            VideoRenderer.shouldTriggerNoOutputFallback(
                isCurrentCodec = true,
                codecLowLatency = true,
                lowLatencyRefused = false,
                keyFrameFed = true,
                outputFormatSeen = true,
                renderedFrames = 0L
            )
        )
        assertFalse(
            VideoRenderer.shouldTriggerNoOutputFallback(
                isCurrentCodec = true,
                codecLowLatency = true,
                lowLatencyRefused = false,
                keyFrameFed = true,
                outputFormatSeen = false,
                renderedFrames = 1L
            )
        )
    }
}
