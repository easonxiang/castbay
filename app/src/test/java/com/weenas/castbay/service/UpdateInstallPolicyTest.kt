package com.weenas.castbay.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInstallPolicyTest {
    @Test
    fun onlyAllowsAnUpdateForTheInstalledPackage() {
        assertTrue(UpdateInstallPolicy.isOwnPackage("com.weenas.castbay", "com.weenas.castbay"))
        assertFalse(UpdateInstallPolicy.isOwnPackage("com.weenas.castbay", "com.example.other"))
        assertFalse(UpdateInstallPolicy.isOwnPackage("com.weenas.castbay", null))
    }

}
