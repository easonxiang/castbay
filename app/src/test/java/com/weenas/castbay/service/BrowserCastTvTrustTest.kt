package com.weenas.castbay.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCastTvTrustTest {
    private val pairwiseId = "A".repeat(43)
    private val local = listOf(BrowserCastTrustedAccount(pairwiseId, 4, "Alice", null))
    private val remote = listOf(RemoteBrowserCastGrant(pairwiseId, 4))

    @Test
    fun trustRequiresMatchingLocalAndRemoteGrant() {
        assertTrue(BrowserCastTrustPolicy.isAllowed(pairwiseId, 4, local, remote))
        assertFalse(BrowserCastTrustPolicy.isAllowed(pairwiseId, 4, local, emptyList()))
        assertFalse(BrowserCastTrustPolicy.isAllowed(pairwiseId, 4, emptyList(), remote))
    }

    @Test
    fun revocationOrVersionChangeAlwaysRequiresConfirmation() {
        assertFalse(BrowserCastTrustPolicy.isAllowed(pairwiseId, 4, local, emptyList()))
        assertFalse(BrowserCastTrustPolicy.isAllowed(pairwiseId, 5, local, listOf(RemoteBrowserCastGrant(pairwiseId, 5))))
        assertFalse(BrowserCastTrustPolicy.isAllowed(null, 4, local, remote))
        assertFalse(BrowserCastTrustPolicy.isAllowed(pairwiseId, null, local, remote))
    }
}
