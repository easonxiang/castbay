package com.weenas.castbay.ui

import com.weenas.castbay.service.NetworkStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class HomePresentationTest {
    @Test
    fun layoutBreaksAtWideHomeThreshold() {
        assertEquals(HomeLayoutMode.NARROW, homeLayoutMode(839))
        assertEquals(HomeLayoutMode.WIDE, homeLayoutMode(840))
    }

    @Test
    fun pairingCodeIsGroupedOnlyForDisplay() {
        assertEquals("641 629", formatPairingCode("641629"))
        assertEquals("12345", formatPairingCode("12345"))
    }

    @Test
    fun clockRespectsTheSystemHourCycle() {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertEquals("0:00", formatHomeClock(Date(0), true, Locale.US))
            assertEquals("12:00", formatHomeClock(Date(0), false, Locale.US))
            assertEquals("13:00", formatHomeClock(Date(13 * 60 * 60 * 1000L), true, Locale.US))
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun networkTargetsUseTypeSpecificFirstChoiceAndFallbackOrder() {
        assertEquals(
            listOf(NetworkSettingsTarget.XIAOMI_ETHERNET, NetworkSettingsTarget.ANDROID_TV_NETWORK,
                NetworkSettingsTarget.WIFI_SETTINGS, NetworkSettingsTarget.SYSTEM_SETTINGS, NetworkSettingsTarget.TCL_SETTINGS),
            networkSettingsTargets(NetworkStatus.Type.ETHERNET)
        )
        assertEquals(
            listOf(NetworkSettingsTarget.XIAOMI_WIFI, NetworkSettingsTarget.ANDROID_TV_NETWORK,
                NetworkSettingsTarget.WIFI_SETTINGS, NetworkSettingsTarget.SYSTEM_SETTINGS, NetworkSettingsTarget.TCL_SETTINGS),
            networkSettingsTargets(NetworkStatus.Type.WIFI)
        )
    }
}
