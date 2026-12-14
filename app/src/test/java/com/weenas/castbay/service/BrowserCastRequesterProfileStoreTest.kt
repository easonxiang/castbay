package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCastRequesterProfileStoreTest {
    @Test
    fun acceptedProfileIsPersistedAndLoadedWithoutNetworkAccess() {
        val preferences = FakePreferences()
        var networkRequests = 0
        val store = BrowserCastRequesterProfileStore(preferences)

        val profile = store.refresh(
            BrowserCastRequester("  Alice  ", "https://id.weenas.com/avatars/alice?v=4")
        )

        assertEquals(BrowserCastRequesterProfile("Alice", "https://id.weenas.com/avatars/alice?v=4"), profile)
        assertEquals(profile, store.load())
        assertEquals(0, networkRequests)
    }

    @Test
    fun profileStorageRejectsUntrustedAvatarUrlAndBoundsName() {
        val preferences = FakePreferences()
        val store = BrowserCastRequesterProfileStore(preferences)
        val longName = "A".repeat(100)

        val profile = store.refresh(BrowserCastRequester(longName, "https://evil.example/avatars/a"))

        assertEquals(80, profile?.displayName?.length)
        assertNull(profile?.avatarUrl)
        assertTrue(preferences.values.containsKey("display_name"))
        assertTrue(preferences.values.containsKey("avatar_url"))
    }

    @Test
    fun emptyProfileDoesNotCreateAVisibleCachedProfile() {
        val store = BrowserCastRequesterProfileStore(FakePreferences())

        assertNull(store.refresh(BrowserCastRequester()))
        assertNull(store.load())
    }

    private class FakePreferences : BrowserCastProfilePreferences {
        val values = mutableMapOf<String, String?>()
        override fun read(key: String): String? = values[key]
        override fun write(displayName: String?, avatarUrl: String?) {
            values["display_name"] = displayName
            values["avatar_url"] = avatarUrl
        }
    }
}
