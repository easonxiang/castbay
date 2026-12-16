package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class DeviceNameTest {
    private fun tvName(system: String?, bluetooth: String? = null, model: String? = null) =
        DeviceName.tvName(system, bluetooth, model, listOf(model))

    @Test
    fun tvNameIsTheSystemNameThenTheModel() {
        assertEquals("Living Room TV", tvName(" Living Room TV ", "Bedroom", "BRAVIA 4K UR2"))
        assertEquals("BRAVIA 4K UR2", tvName(null, model = "BRAVIA 4K UR2"))
        assertEquals("TCL Android TV", tvName("TCL_Android_TV"))
        assertEquals("", tvName(" ", "", ""))
        assertEquals("", tvName("castbay"))
    }

    @Test
    fun aProductCodeGivesWayToTheBluetoothName() {
        // TCL: the device name is the product code; the owner's name is the Bluetooth name.
        assertEquals("卧室电视TCL", tvName("tcl_m7642", "卧室电视TCL", "tcl_m7642"))
        assertEquals("卧室电视TCL", tvName("M7642", "卧室电视TCL", "m7642"))
        // With no Bluetooth name, the code is still better than nothing.
        assertEquals("tcl m7642", tvName("tcl_m7642", null, "tcl_m7642"))
    }

    @Test
    fun appendsTheTvName() {
        assertEquals("CastBay (客厅电视)", DeviceName.compose("CastBay", "客厅电视"))
        assertEquals("CastBay", DeviceName.compose("CastBay", ""))
        assertEquals("${DeviceName.BRAND} (BRAVIA)", DeviceName.compose(" ", "BRAVIA"))
        // Not twice when the chosen name already has it.
        assertEquals("客厅电视", DeviceName.compose("客厅电视", "客厅电视"))
    }

    @Test
    fun staysWithinTheMdnsLimit() {
        val name = DeviceName.compose("CastBay", "客厅".repeat(30))
        assertTrue(name.toByteArray(Charsets.UTF_8).size + 13 <= 63)
        assertTrue(name.startsWith("CastBay (客厅") && name.endsWith(")"))
        assertTrue(DeviceName.compose("映".repeat(40), "TV").toByteArray(Charsets.UTF_8).size + 13 <= 63)
        val emojiName = DeviceName.compose("😀".repeat(40), "电视")
        assertTrue(emojiName.toByteArray(Charsets.UTF_8).size + 13 <= 63)
        assertTrue(!emojiName.last().isHighSurrogate())
    }

    @Test
    fun initialNameUsesChineseScriptAndRegionRatherThanLanguageAlone() {
        assertEquals("映湾投屏", DeviceName.initialName(Locale.forLanguageTag("zh-CN"), debugBuild = false))
        assertEquals("映灣投屏", DeviceName.initialName(Locale.forLanguageTag("zh-TW"), debugBuild = false))
        assertEquals("映灣投屏", DeviceName.initialName(Locale.forLanguageTag("zh-HK"), debugBuild = false))
        assertEquals("映灣投屏", DeviceName.initialName(Locale.forLanguageTag("zh-MO"), debugBuild = false))
        assertEquals("映灣投屏", DeviceName.initialName(Locale.forLanguageTag("zh-Hant"), debugBuild = false))
        assertEquals("映湾投屏", DeviceName.initialName(Locale.forLanguageTag("zh-Hans"), debugBuild = false))
        assertEquals("CastBay", DeviceName.initialName(Locale.forLanguageTag("ja-JP"), debugBuild = false))
        assertEquals("CastBay", DeviceName.initialName(Locale.forLanguageTag("en-US"), debugBuild = false))
    }

    @Test
    fun debugBuildsUseBrandPresetWithoutDevSuffix() {
        assertEquals("映湾投屏", DeviceName.initialName(Locale.forLanguageTag("zh-CN"), debugBuild = true))
        assertEquals("映灣投屏", DeviceName.initialName(Locale.forLanguageTag("zh-TW"), debugBuild = true))
        assertEquals("CastBay", DeviceName.initialName(Locale.forLanguageTag("en-US"), debugBuild = true))
    }

    @Test
    fun onlyAnEmptyFreshInstallInitializesTheName() {
        assertTrue(DeviceName.shouldInitializeName(hasStoredName = false, hasOtherPreferences = false, freshInstall = true))
        assertTrue(!DeviceName.shouldInitializeName(hasStoredName = true, hasOtherPreferences = false, freshInstall = true))
        assertTrue(!DeviceName.shouldInitializeName(hasStoredName = false, hasOtherPreferences = true, freshInstall = true))
        assertTrue(!DeviceName.shouldInitializeName(hasStoredName = false, hasOtherPreferences = false, freshInstall = false))
    }

    @Test
    fun duplicateTvNameIsNotAppendedTwiceAndDifferentTvNamesStayDistinct() {
        assertEquals("映湾投屏 (Sony TV)", DeviceName.compose("映湾投屏 (Sony TV)", "Sony TV"))
        assertTrue(DeviceName.compose("映湾投屏", "Sony TV") != DeviceName.compose("映湾投屏", "Google TV"))
    }

    @Test
    fun aSavedNameDoesNotChangeWhenTheSystemLanguageChanges() {
        val manuallyNamed = ReceiverSettings(deviceName = "Living Room", tvName = "Sony TV")
        val afterLanguageChange = manuallyNamed.copy(language = ReceiverSettings.LANGUAGE_ZH_TW)
        assertEquals("Living Room", afterLanguageChange.deviceName)
        assertEquals("Living Room (Sony TV)", afterLanguageChange.advertisedName)
        assertTrue(!DeviceName.shouldInitializeName(hasStoredName = true, hasOtherPreferences = true, freshInstall = false))
    }

    @Test
    fun settingsAdvertiseTheComposedName() {
        val settings = ReceiverSettings(tvName = "BRAVIA")
        assertEquals("${DeviceName.BRAND} (BRAVIA)", settings.advertisedName)
        assertEquals(DeviceName.BRAND, settings.copy(appendTvName = false).advertisedName)
        assertTrue(settings.copy(appendTvName = false).needsRestartComparedTo(settings))
    }
}
