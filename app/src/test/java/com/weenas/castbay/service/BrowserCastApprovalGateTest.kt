package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCastApprovalGateTest {

    private class Harness(
        timeoutMs: Long = BrowserCastApprovalGate.APPROVAL_TIMEOUT_MS,
        cooldownMs: Long = BrowserCastApprovalGate.REJECT_COOLDOWN_MS
    ) {
        var nowMs = 1_000L
        val signals = mutableListOf<String>()
        val pendingEvents = mutableListOf<Boolean>()
        val requesterEvents = mutableListOf<BrowserCastRequester?>()
        var rejectedCount = 0
        private var scheduledTimeout: (() -> Unit)? = null

        val gate = BrowserCastApprovalGate(
            timeoutMs = timeoutMs,
            cooldownMs = cooldownMs,
            clockMs = { nowMs },
            scheduleTimeout = { _, action ->
                scheduledTimeout = action
                { if (scheduledTimeout === action) scheduledTimeout = null }
            },
            sendSignal = { signals += it },
            onPendingChanged = {
                pendingEvents += (it != null)
                requesterEvents += it
            },
            onRejected = { rejectedCount++ }
        )

        fun fireTimeout() {
            val action = scheduledTimeout
            scheduledTimeout = null
            action?.invoke()
        }

        fun hasScheduledTimeout(): Boolean = scheduledTimeout != null
    }

    @Test
    fun peerJoinedPromptsAndApproveSendsApprove() {
        val h = Harness()
        h.gate.onPeerJoined(canStart = true)
        assertTrue(h.gate.isPending())
        assertEquals(listOf(true), h.pendingEvents)
        assertTrue(h.hasScheduledTimeout())

        h.gate.answer(allow = true)
        assertFalse(h.gate.isPending())
        assertFalse(h.hasScheduledTimeout())
        assertEquals(listOf(true, false), h.pendingEvents)
        assertEquals(listOf("approve"), h.signals)
        assertEquals(0, h.rejectedCount)
    }

    @Test
    fun declineSendsRejectAndTriggersCooldown() {
        val h = Harness()
        h.gate.onPeerJoined(canStart = true)
        h.gate.answer(allow = false)

        assertFalse(h.gate.isPending())
        assertFalse(h.hasScheduledTimeout())
        assertEquals(listOf("reject"), h.signals)
        assertEquals(1, h.rejectedCount)

        // Repeated request within cooldown auto-rejects without prompting
        h.nowMs += 5_000L
        h.gate.onPeerJoined(canStart = true)
        assertFalse(h.gate.isPending())
        assertEquals(listOf(true, false), h.pendingEvents)
        assertEquals(listOf("reject", "reject"), h.signals)
        assertEquals(2, h.rejectedCount)

        // After cooldown expires, new request prompts again
        h.nowMs += BrowserCastApprovalGate.REJECT_COOLDOWN_MS
        h.gate.onPeerJoined(canStart = true)
        assertTrue(h.gate.isPending())
        assertEquals(listOf(true, false, true), h.pendingEvents)
    }

    @Test
    fun timeoutSendsRejectAndTriggersCooldown() {
        val h = Harness()
        h.gate.onPeerJoined(canStart = true)
        h.nowMs += BrowserCastApprovalGate.APPROVAL_TIMEOUT_MS
        h.fireTimeout()

        assertFalse(h.gate.isPending())
        assertEquals(listOf(true, false), h.pendingEvents)
        assertEquals(listOf("reject"), h.signals)
        assertEquals(1, h.rejectedCount)

        // Immediate retry after timeout is suppressed by cooldown
        h.nowMs += 1_000L
        h.gate.onPeerJoined(canStart = true)
        assertFalse(h.gate.isPending())
        assertEquals(listOf("reject", "reject"), h.signals)
    }

    @Test
    fun busyReceiverAutoRejectsWithoutPrompting() {
        val h = Harness()
        h.gate.onPeerJoined(canStart = false)
        assertFalse(h.gate.isPending())
        assertTrue(h.pendingEvents.isEmpty())
        assertEquals(listOf("reject"), h.signals)
        assertEquals(1, h.rejectedCount)
    }

    @Test
    fun duplicatePeerJoinedWhilePendingIsIgnored() {
        val h = Harness()
        h.gate.onPeerJoined(canStart = true)
        h.gate.onPeerJoined(canStart = true)
        assertEquals(listOf(true), h.pendingEvents)
        assertTrue(h.signals.isEmpty())
    }

    @Test
    fun peerLeftCancelsPendingPromptWithoutSendingReject() {
        val h = Harness()
        h.gate.onPeerJoined(canStart = true)
        h.gate.onPeerLeft()
        assertFalse(h.gate.isPending())
        assertFalse(h.hasScheduledTimeout())
        assertEquals(listOf(true, false), h.pendingEvents)
        assertTrue(h.signals.isEmpty())
        assertEquals(0, h.rejectedCount)
    }

    @Test
    fun peerJoinedPropagatesRequesterProfile() {
        val h = Harness()
        val requester = BrowserCastRequester(
            displayName = "Alice",
            avatarUrl = "https://cdn.example.com/alice.png"
        )
        h.gate.onPeerJoined(canStart = true, requester = requester)
        assertEquals(listOf<BrowserCastRequester?>(requester), h.requesterEvents)

        h.gate.answer(allow = true)
        assertEquals(listOf(requester, null), h.requesterEvents)
    }

    @Test
    fun parseRequesterExtractsValidFieldsAndFallsBackOnInvalidOrMissing() {
        val full = BrowserCastReceiver.parseRequester(
            org.json.JSONObject(
                """{"type":"peer-joined","requester":{"displayName":"  Alice  ","avatarUrl":"https://cdn.example.com/a.png"}}"""
            )
        )
        assertEquals("Alice", full.displayName)
        assertEquals("https://cdn.example.com/a.png", full.avatarUrl)

        val bare = BrowserCastReceiver.parseRequester(
            org.json.JSONObject("""{"type":"peer-joined"}""")
        )
        assertEquals(BrowserCastRequester(displayName = null, avatarUrl = null), bare)

        val emptyAndBadUrl = BrowserCastReceiver.parseRequester(
            org.json.JSONObject(
                """{"type":"peer-joined","requester":{"displayName":"   ","avatarUrl":"javascript:alert(1)"}}"""
            )
        )
        assertEquals(BrowserCastRequester(displayName = null, avatarUrl = null), emptyAndBadUrl)
    }
}
