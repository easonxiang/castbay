package com.weenas.castbay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class MainActivityApi23Test {
    @Test
    fun activityCanBeInstantiatedOnMinimumSupportedApi() {
        assertEquals(23, RuntimeEnvironment.getApiLevel())
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()

        assertNotNull(activity)
        assertFalse(
            "API-24 frame metric listener must not be an Activity field",
            MainActivity::class.java.declaredFields.any {
                it.type.name == "android.view.Window\$OnFrameMetricsAvailableListener"
            }
        )
    }
}
