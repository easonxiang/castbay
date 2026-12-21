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
            sendSignal = { type, alwaysAllow -> signals += if (alwaysAllow) "$type:true" else type },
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
    fun alwaysAllowIsAnExplicitApproveFlag() {
        val h = Harness()
        h.gate.onPeerJoined(canStart = true)
        h.gate.answer(allow = true, alwaysAllow = true)
        assertEquals(listOf("approve:true"), h.signals)
    }

    @Test
    fun trustedPeerIsAutoApprovedWithoutOpeningPrompt() {
        val h = Harness()
        h.gate.onPeerJoined(canStart = true, requester = BrowserCastRequester(displayName = "Alice"), autoApprove = true)
        assertFalse(h.gate.isPending())
        assertTrue(h.pendingEvents.isEmpty())
        assertEquals(listOf("approve"), h.signals)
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
    fun trustRevocationClearsRejectionCooldownForFreshPairing() {
        val h = Harness()
        h.gate.onPeerJoined(canStart = true)
        h.gate.answer(allow = false)
        assertFalse(h.gate.isPending())

        h.gate.onTrustRevoked()
        h.gate.onPeerJoined(canStart = true, requester = BrowserCastRequester(displayName = "Alice"))

        assertTrue(h.gate.isPending())
        assertEquals(listOf(true, false, true), h.pendingEvents)
        assertEquals(listOf("reject"), h.signals)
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
            avatarUrl = "https://cdn.example.com/alice.png",
            deadlineElapsedMs = 61_000L
        )
        h.gate.onPeerJoined(canStart = true, requester = requester)
        assertEquals(listOf<BrowserCastRequester?>(requester), h.requesterEvents)

        h.gate.answer(allow = true)
        assertEquals(listOf(requester, null), h.requesterEvents)
    }

    @Test
    fun parseRequesterExtractsValidFieldsAndRejectsUnsafeUrlsAndNonStrings() {
        val full = BrowserCastReceiver.parseRequester(
            org.json.JSONObject(
                """{"type":"peer-joined","requester":{"displayName":"  Alice  ","avatarUrl":"https://id.weenas.com/avatars/abc123"}}"""
            )
        )
        assertEquals("Alice", full.displayName)
        assertEquals("https://id.weenas.com/avatars/abc123", full.avatarUrl)

        val bare = BrowserCastReceiver.parseRequester(
            org.json.JSONObject("""{"type":"peer-joined"}""")
        )
        assertEquals(BrowserCastRequester(displayName = null, avatarUrl = null), bare)

        val identityOnly = BrowserCastReceiver.parseRequester(
            org.json.JSONObject("""{"type":"peer-joined","trust":{"pairwiseId":"${"A".repeat(43)}","grantVersion":3}}""")
        )
        assertEquals("A".repeat(43), identityOnly.pairwiseId)
        assertEquals(3, identityOnly.grantVersion)

        val nonStrings = BrowserCastReceiver.parseRequester(
            org.json.JSONObject(
                """{"type":"peer-joined","requester":{"displayName":12345,"avatarUrl":{"url":"https://id.weenas.com/avatars/a"}}}"""
            )
        )
        assertEquals(BrowserCastRequester(displayName = null, avatarUrl = null), nonStrings)

        val invalidUrls = listOf(
            "javascript:alert(1)",
            "http://id.weenas.com/avatars/abc123",
            "https://cdn.example.com/a.png",
            "https://evil.example/avatars/abc123",
            "https://id.weenas.com@evil.example/avatars/abc123",
            "https://id.weenas.com:8443/avatars/abc123",
            "https://id.weenas.com/other/a.png",
            "https://id.weenas.com/avatars/"
        )
        for (badUrl in invalidUrls) {
            val parsed = BrowserCastReceiver.parseRequester(
                org.json.JSONObject(
                    """{"type":"peer-joined","requester":{"displayName":"   ","avatarUrl":"$badUrl"}}"""
                )
            )
            assertEquals("Expected $badUrl to be rejected", BrowserCastRequester(displayName = null, avatarUrl = null), parsed)
        }
    }

    @Test
    fun reconnectingChineseRequesterKeepsUtf8ThroughSignalParsingAndProfileCache() {
        val displayName = "川流不息 🐸"
        val signal = org.json.JSONObject()
            .put("type", "peer-joined")
            .put("requester", org.json.JSONObject().put("displayName", displayName))
        val parsed = BrowserCastReceiver.parseRequester(org.json.JSONObject(signal.toString()))
        val store = BrowserCastRequesterProfileStore(object : BrowserCastProfilePreferences {
            private var cachedName: String? = null
            override fun read(key: String): String? = if (key == "display_name") cachedName else null
            override fun write(displayName: String?, avatarUrl: String?) { cachedName = displayName }
        })

        assertEquals(displayName, parsed.displayName)
        assertEquals(displayName, store.refresh(parsed)?.displayName)
        assertEquals(displayName, store.load()?.displayName)

        val longUnicodeName = "川流不息".repeat(20) + "😀tail"
        val boundedName = store.refresh(BrowserCastRequester(displayName = longUnicodeName))?.displayName.orEmpty()
        assertEquals(80, boundedName.codePointCount(0, boundedName.length))
        assertFalse(boundedName.lastOrNull()?.isHighSurrogate() == true)
    }

    @Test
    fun peerJoinDoesNotInvalidateTheActiveDirectSocketGeneration() {
        val generations = BrowserCastReceiverGenerations()
        val directSocket = generations.nextDirectSocket()

        val peerRequest = generations.nextPeerRequest()

        assertTrue(generations.isCurrentDirectSocket(directSocket))
        assertTrue(generations.isCurrentPeerRequest(peerRequest))

        generations.nextDirectSocket()
        assertFalse(generations.isCurrentDirectSocket(directSocket))
    }

    @Test
    fun avatarSampleSizeAndCodePointInitialHandleBoundsAndSurrogates() {
        assertEquals(0, com.weenas.castbay.ui.computeAvatarSampleSize(0, 100))
        assertEquals(0, com.weenas.castbay.ui.computeAvatarSampleSize(5000, 100))
        assertEquals(1, com.weenas.castbay.ui.computeAvatarSampleSize(128, 128))
        assertEquals(8, com.weenas.castbay.ui.computeAvatarSampleSize(1024, 1024))
        assertEquals("😀", com.weenas.castbay.ui.firstCodePointInitial("😀Alice"))
        assertEquals("A", com.weenas.castbay.ui.firstCodePointInitial("alice"))
        assertEquals("Y", com.weenas.castbay.ui.firstCodePointInitial(""))
        assertEquals("Reject (60s)", com.weenas.castbay.ui.formatRejectCountdown("Reject", 60))
        assertEquals("拒绝 (0s)", com.weenas.castbay.ui.formatRejectCountdown("拒绝", -1))
        // Mid-way dialog display derives remaining seconds from monotonic deadline
        assertEquals(40, com.weenas.castbay.ui.remainingSecondsUntil(deadlineElapsedMs = 70_000L, nowElapsedMs = 30_000L))
        assertEquals(1, com.weenas.castbay.ui.remainingSecondsUntil(deadlineElapsedMs = 70_000L, nowElapsedMs = 69_001L))
        assertEquals(0, com.weenas.castbay.ui.remainingSecondsUntil(deadlineElapsedMs = 70_000L, nowElapsedMs = 70_000L))
        assertEquals(0, com.weenas.castbay.ui.remainingSecondsUntil(deadlineElapsedMs = 0L, nowElapsedMs = 10_000L))
    }
}
