package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.ArrayDeque

class VideoRendererBacklogTest {
    private data class TestFrame(val id: String, val isConfig: Boolean = false, val isKey: Boolean = false)

    @Test
    fun fullBacklogWithoutKeyFramesPreservesPFramesToAvoidFreeze() {
        val queue = ArrayDeque<TestFrame>().apply {
            addLast(TestFrame("sps-pps", isConfig = true))
            addLast(TestFrame("p1"))
            addLast(TestFrame("p2"))
            addLast(TestFrame("p3"))
        }

        val result = VideoRenderer.applyBacklogPolicy(
            pendingFrames = queue,
            incomingIsKey = false,
            isConfig = { it.isConfig },
            isKey = { it.isKey }
        )

        assertEquals(0, result.droppedCount)
        assertFalse(result.shouldDropIncoming)
        assertEquals(listOf("sps-pps", "p1", "p2", "p3"), queue.map { it.id })
    }

    @Test
    fun fullBacklogWithIncomingKeyFrameFlushesStaleFramesButKeepsConfig() {
        val queue = ArrayDeque<TestFrame>().apply {
            addLast(TestFrame("sps-pps", isConfig = true))
            addLast(TestFrame("p1"))
            addLast(TestFrame("p2"))
        }

        val result = VideoRenderer.applyBacklogPolicy(
            pendingFrames = queue,
            incomingIsKey = true,
            isConfig = { it.isConfig },
            isKey = { it.isKey }
        )

        assertEquals(2, result.droppedCount)
        assertFalse(result.shouldDropIncoming)
        assertEquals(listOf("sps-pps"), queue.map { it.id })
    }

    @Test
    fun fullBacklogWithQueuedKeyFrameJumpsToLatestKeyFrame() {
        val queue = ArrayDeque<TestFrame>().apply {
            addLast(TestFrame("sps-pps", isConfig = true))
            addLast(TestFrame("p1"))
            addLast(TestFrame("k1", isKey = true))
            addLast(TestFrame("p2"))
            addLast(TestFrame("k2", isKey = true))
            addLast(TestFrame("p3"))
        }

        val result = VideoRenderer.applyBacklogPolicy(
            pendingFrames = queue,
            incomingIsKey = false,
            isConfig = { it.isConfig },
            isKey = { it.isKey }
        )

        assertEquals(3, result.droppedCount)
        assertFalse(result.shouldDropIncoming)
        assertEquals(listOf("sps-pps", "k2", "p3"), queue.map { it.id })
    }
}
