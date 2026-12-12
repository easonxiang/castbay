package com.weenas.castbay

import org.junit.Assert.assertTrue
import org.junit.Test

class DistributionFlavorTest {
    @Test
    fun standardBuildEnablesInAppUpdates() {
        assertTrue(BuildConfig.SELF_UPDATE)
    }
}
