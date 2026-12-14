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

    @Test
    fun browserCastDefaultsToAllowAndDpadMovesAcrossThreeActions() {
        assertEquals(BrowserCastApprovalAction.ALLOW, BrowserCastApprovalFocusPolicy.initialAction)
        assertEquals(
            BrowserCastApprovalAction.REJECT,
            BrowserCastApprovalFocusPolicy.nextAction(BrowserCastApprovalAction.ALLOW, ApprovalPromptDirection.LEFT)
        )
        assertEquals(
            BrowserCastApprovalAction.ALWAYS_ALLOW,
            BrowserCastApprovalFocusPolicy.nextAction(BrowserCastApprovalAction.ALLOW, ApprovalPromptDirection.RIGHT)
        )
        assertEquals(
            BrowserCastApprovalAction.ALLOW,
            BrowserCastApprovalFocusPolicy.nextAction(BrowserCastApprovalAction.REJECT, ApprovalPromptDirection.RIGHT)
        )
        assertEquals(
            BrowserCastApprovalAction.ALLOW,
            BrowserCastApprovalFocusPolicy.nextAction(BrowserCastApprovalAction.ALWAYS_ALLOW, ApprovalPromptDirection.LEFT)
        )
        assertNull(BrowserCastApprovalFocusPolicy.nextAction(BrowserCastApprovalAction.REJECT, ApprovalPromptDirection.LEFT))
        assertNull(BrowserCastApprovalFocusPolicy.nextAction(BrowserCastApprovalAction.ALWAYS_ALLOW, ApprovalPromptDirection.RIGHT))
    }
}
