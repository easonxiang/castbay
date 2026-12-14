package com.weenas.castbay.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApprovalPromptFocusPolicyTest {
    @Test
    fun confirmationStartsOnAllowAndDpadCanReachRejectAndReturn() {
        assertEquals(ApprovalPromptAction.ALLOW, ApprovalPromptFocusPolicy.initialAction)
        assertEquals(
            ApprovalPromptAction.REJECT,
            ApprovalPromptFocusPolicy.nextAction(ApprovalPromptAction.ALLOW, ApprovalPromptDirection.RIGHT)
        )
        assertEquals(
            ApprovalPromptAction.ALLOW,
            ApprovalPromptFocusPolicy.nextAction(ApprovalPromptAction.REJECT, ApprovalPromptDirection.LEFT)
        )
        assertNull(ApprovalPromptFocusPolicy.nextAction(ApprovalPromptAction.ALLOW, ApprovalPromptDirection.LEFT))
    }
}
