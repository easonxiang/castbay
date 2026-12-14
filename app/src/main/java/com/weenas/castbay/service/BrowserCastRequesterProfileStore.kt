package com.weenas.castbay.service

import android.content.Context
import android.content.SharedPreferences

internal fun String.takeBrowserCastCodePoints(limit: Int): String =
    substring(0, offsetByCodePoints(0, codePointCount(0, length).coerceAtMost(limit)))

data class BrowserCastRequesterProfile(
    val displayName: String?,
    val avatarUrl: String?
) {
    fun asRequester() = BrowserCastRequester(displayName = displayName, avatarUrl = avatarUrl)
}

internal interface BrowserCastProfilePreferences {
    fun read(key: String): String?
    fun write(displayName: String?, avatarUrl: String?)
}

/** Stores only the last approved browser's public profile; pairing credentials are never persisted here. */
internal class BrowserCastRequesterProfileStore(
    private val preferences: BrowserCastProfilePreferences
) {
    fun load(): BrowserCastRequesterProfile? {
        val displayName = preferences.read(KEY_DISPLAY_NAME)
            ?.trim()?.takeBrowserCastCodePoints(MAX_DISPLAY_NAME_CODE_POINTS)?.takeIf(String::isNotEmpty)
        val avatarUrl = preferences.read(KEY_AVATAR_URL)
            ?.takeIf { BrowserCastReceiver.isValidAvatarUrl(it) }
        return BrowserCastRequesterProfile(displayName, avatarUrl)
            .takeIf { it.displayName != null || it.avatarUrl != null }
    }

    /** Persists a new accepted signaling profile asynchronously through SharedPreferences.apply(). */
    fun refresh(requester: BrowserCastRequester): BrowserCastRequesterProfile? {
        val profile = BrowserCastRequesterProfile(
            displayName = requester.displayName?.trim()?.takeBrowserCastCodePoints(MAX_DISPLAY_NAME_CODE_POINTS)?.takeIf(String::isNotEmpty),
            avatarUrl = requester.avatarUrl?.takeIf { BrowserCastReceiver.isValidAvatarUrl(it) }
        )
        preferences.write(profile.displayName, profile.avatarUrl)
        return load()
    }

    companion object {
        private const val PREFS = "browser_cast_requester_profile"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_AVATAR_URL = "avatar_url"
        private const val MAX_DISPLAY_NAME_CODE_POINTS = 80

        fun forContext(context: Context): BrowserCastRequesterProfileStore {
            val preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return BrowserCastRequesterProfileStore(SharedPreferencesAdapter(preferences))
        }
    }

    private class SharedPreferencesAdapter(private val preferences: SharedPreferences) : BrowserCastProfilePreferences {
        override fun read(key: String): String? = preferences.getString(key, null)

        override fun write(displayName: String?, avatarUrl: String?) {
            preferences.edit()
                .putString(KEY_DISPLAY_NAME, displayName)
                .putString(KEY_AVATAR_URL, avatarUrl)
                .apply()
        }
    }
}
