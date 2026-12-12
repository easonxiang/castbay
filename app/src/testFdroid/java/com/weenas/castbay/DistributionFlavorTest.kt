package com.weenas.castbay

import org.junit.Assert.assertFalse
import org.junit.Test

class DistributionFlavorTest {
    @Test
    fun fdroidBuildDisablesInAppUpdates() {
        assertFalse(BuildConfig.SELF_UPDATE)
    }
}
