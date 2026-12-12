package com.weenas.castbay.service

import com.weenas.castbay.R
import org.junit.Assert.assertEquals
import org.junit.Test

class ReceiverIssueMessagesTest {
    @Test
    fun everyFailureKindMapsToLocalizedCopyInsteadOfNativeText() {
        val expected = mapOf(
            ReceiverIssue.Kind.UNKNOWN to R.string.error_receiver_unknown,
            ReceiverIssue.Kind.DISCOVERY_START to R.string.error_discovery_action,
            ReceiverIssue.Kind.STARTUP_TIMEOUT to R.string.error_startup_timeout_action,
            ReceiverIssue.Kind.REMOTE_DISCONNECTED to R.string.disconnect_remote_action,
            ReceiverIssue.Kind.NETWORK_INTERRUPTED to R.string.disconnect_network_action
        )

        expected.forEach { (kind, resourceId) ->
            assertEquals(kind.name, resourceId, ReceiverIssueMessages.forScreen(ReceiverIssue(kind)).resourceId)
        }
        assertEquals(R.string.error_receiver_unknown, ReceiverIssueMessages.forScreen(null).resourceId)
    }

    @Test
    fun exhaustedAutomaticRetriesIncludeTheAttemptCount() {
        val message = ReceiverIssueMessages.forScreen(
            ReceiverIssue(ReceiverIssue.Kind.UNKNOWN, automaticRetries = 3, retriesExhausted = true)
        )

        assertEquals(R.string.error_retry_exhausted, message.resourceId)
        assertEquals(3, message.retryCount)
    }

    @Test
    fun anAvailableAutomaticRetryDoesNotClaimThatRetriesAreExhausted() {
        val message = ReceiverIssueMessages.forScreen(
            ReceiverIssue(ReceiverIssue.Kind.STARTUP_TIMEOUT, automaticRetries = 1, retriesExhausted = false)
        )

        assertEquals(R.string.error_startup_timeout_action, message.resourceId)
        assertEquals(null, message.retryCount)
    }
}
