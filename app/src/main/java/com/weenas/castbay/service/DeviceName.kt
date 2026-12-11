package com.weenas.castbay.service

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.provider.Settings
import java.util.Locale

/**
 * The name senders list this TV under: the chosen name followed by the TV's own device name (or
 * model), e.g. "CastBay (Living Room TV)", so several TVs on one network tell apart.
 */
object DeviceName {
    /** Debug builds (installed beside the release app) are listed apart from it. */
    val BRAND = if (com.weenas.castbay.BuildConfig.DEBUG) "CastBay Dev" else "CastBay"

    /** The RAOP instance name adds a 12-byte device ID and '@' before this display name. */
    private const val RAOP_PREFIX_BYTES = 13
    private const val MAX_MDNS_LABEL_BYTES = 63
    private const val MAX_BYTES = MAX_MDNS_LABEL_BYTES - RAOP_PREFIX_BYTES

    /** Default name for a genuinely new installation, based on the device locale. */
    fun initialName(locale: Locale, debugBuild: Boolean): String {
        val localizedName = when {
            locale.language != "zh" -> "CastBay"
            locale.script.equals("Hant", ignoreCase = true) || locale.country in TRADITIONAL_CHINESE_REGIONS -> "映灣投屏"
            else -> "映湾投屏"
        }
        return if (debugBuild) "$localizedName Dev" else localizedName
    }

    /** Uses the system locale even if CastBay's in-app language was explicitly changed. */
    fun systemLocale(): Locale {
        val configuration = Resources.getSystem().configuration
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            configuration.locales.get(0) ?: Locale.getDefault()
        } else {
            @Suppress("DEPRECATION")
            configuration.locale ?: Locale.getDefault()
        }
    }

    /** A fresh install has equal install/update times; upgrades retain the older first-install time. */
    fun isFreshInstall(context: Context): Boolean = runCatching {
        @Suppress("DEPRECATION")
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        packageInfo.firstInstallTime == packageInfo.lastUpdateTime
    }.getOrDefault(false)

    internal fun shouldInitializeName(hasStoredName: Boolean, hasOtherPreferences: Boolean, freshInstall: Boolean): Boolean =
        !hasStoredName && !hasOtherPreferences && freshInstall

    /**
     * The TV's name as its owner set it: the device name in its Settings, or, where the maker
     * leaves that as a product code (TCL: "tcl_m7642") and keeps the user's name as the
     * Bluetooth name ("卧室电视TCL"), that; else the model. "" if nothing is usable.
     */
    fun tvName(context: Context): String {
        val resolver = context.contentResolver
        val system = runCatching { Settings.Global.getString(resolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        // Not a public setting; some Android versions refuse it, hence runCatching.
        val bluetooth = runCatching { Settings.Secure.getString(resolver, "bluetooth_name") }.getOrNull()
        return tvName(system, bluetooth, Build.MODEL, listOf(Build.MODEL, Build.DEVICE, Build.PRODUCT))
    }

    internal fun tvName(system: String?, bluetooth: String?, model: String?, productCodes: List<String?>): String {
        val codes = productCodes.mapNotNull { it?.trim()?.lowercase() }.toSet()
        fun isCode(name: String) = name.lowercase() in codes || PRODUCT_CODE.matches(name)
        val system = system?.trim().orEmpty()
        return listOf(system.takeUnless { isCode(it) }, bluetooth, system, model)
            // Some makers' names read like identifiers ("TCL_Android_TV").
            .map { it?.replace('_', ' ')?.trim().orEmpty() }
            .firstOrNull { it.isNotEmpty() && !it.equals(BRAND, ignoreCase = true) && !it.equals("CastBay", ignoreCase = true) }
            .orEmpty()
    }

    /** Lowercase letters and digits joined by underscores, e.g. "tcl_m7642": a code, not a name. */
    private val PRODUCT_CODE = Regex("[a-z0-9]+(_[a-z0-9]+)+")

    /** [name] with "([tvName])" after it, unless [tvName] is empty or already in it. */
    fun compose(name: String, tvName: String): String {
        val base = name.trim().ifEmpty { BRAND }
        if (tvName.isEmpty() || base.contains(tvName, ignoreCase = true)) {
            return fitForMdnsLabel(base, prefixBytes = RAOP_PREFIX_BYTES)
        }
        var tv = tvName
        while ("$base ($tv)".toByteArray(Charsets.UTF_8).size > MAX_BYTES && tv.isNotEmpty()) {
            tv = dropLastCodePoint(tv).trimEnd()
        }
        return if (tv.isEmpty()) {
            fitForMdnsLabel(base, prefixBytes = RAOP_PREFIX_BYTES)
        } else {
            fitForMdnsLabel("$base ($tv)", prefixBytes = RAOP_PREFIX_BYTES)
        }
    }

    /** Keeps a DNS-SD label within 63 UTF-8 bytes, reserving room for an optional prefix. */
    fun fitForMdnsLabel(name: String, prefixBytes: Int = 0): String {
        val maxBytes = (MAX_MDNS_LABEL_BYTES - prefixBytes).coerceAtLeast(0)
        var fitted = name
        while (fitted.toByteArray(Charsets.UTF_8).size > maxBytes) fitted = dropLastCodePoint(fitted)
        return fitted.trimEnd()
    }

    private fun dropLastCodePoint(value: String): String =
        value.substring(0, value.offsetByCodePoints(value.length, -1))

    private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")
}
