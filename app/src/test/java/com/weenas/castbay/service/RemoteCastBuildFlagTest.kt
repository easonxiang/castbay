package com.weenas.castbay.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteCastBuildFlagTest {
    @Test
    fun `disabled build flag blocks browser cast even when old setting is enabled`() {
        assertFalse(shouldStartBrowserCast(remoteCastEnabled = false, webCastingEnabled = true))
        assertFalse(shouldStartBrowserCast(remoteCastEnabled = false, webCastingEnabled = false))
    }

    @Test
    fun `enabled build flag respects webCastingEnabled setting`() {
        assertTrue(shouldStartBrowserCast(remoteCastEnabled = true, webCastingEnabled = true))
        assertFalse(shouldStartBrowserCast(remoteCastEnabled = true, webCastingEnabled = false))
    }
}
