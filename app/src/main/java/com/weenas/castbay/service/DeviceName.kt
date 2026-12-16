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

    const val MAX_CUSTOM_LENGTH = 16

    const val PRESET_BRAND = "brand"
    const val PRESET_LIVING_ROOM = "living_room"
    const val PRESET_MASTER_BEDROOM = "master_bedroom"
    const val PRESET_SECOND_BEDROOM = "second_bedroom"
    const val PRESET_STUDY = "study"
    const val PRESET_OUTDOOR = "outdoor"

    val PRESET_KEYS = listOf(
        PRESET_BRAND,
        PRESET_LIVING_ROOM,
        PRESET_MASTER_BEDROOM,
        PRESET_SECOND_BEDROOM,
        PRESET_STUDY,
        PRESET_OUTDOOR,
    )

    private val LEGACY_PRESET_MAP: Map<String, String> = mapOf(
        "CastBay" to PRESET_BRAND,
        "CastBay Dev" to PRESET_BRAND,
        "映湾投屏" to PRESET_BRAND,
        "映湾投屏 Dev" to PRESET_BRAND,
        "映灣投屏" to PRESET_BRAND,
        "映灣投屏 Dev" to PRESET_BRAND,
        "Living Room" to PRESET_LIVING_ROOM,
        "客厅" to PRESET_LIVING_ROOM,
        "客廳" to PRESET_LIVING_ROOM,
        "リビング" to PRESET_LIVING_ROOM,
        "Master Bedroom" to PRESET_MASTER_BEDROOM,
        "主卧" to PRESET_MASTER_BEDROOM,
        "主臥" to PRESET_MASTER_BEDROOM,
        "主寝室" to PRESET_MASTER_BEDROOM,
        "Second Bedroom" to PRESET_SECOND_BEDROOM,
        "次卧" to PRESET_SECOND_BEDROOM,
        "次臥" to PRESET_SECOND_BEDROOM,
        "寝室2" to PRESET_SECOND_BEDROOM,
        "Study" to PRESET_STUDY,
        "书房" to PRESET_STUDY,
        "書房" to PRESET_STUDY,
        "書斎" to PRESET_STUDY,
        "Outdoor" to PRESET_OUTDOOR,
        "户外" to PRESET_OUTDOOR,
        "戶外" to PRESET_OUTDOOR,
        "屋外" to PRESET_OUTDOOR,
    )

    fun isPresetKey(value: String): Boolean = value in PRESET_KEYS

    /** Migrates any legacy localized preset label to its stable preset key; custom names stay as-is. */
    fun migrateToKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return PRESET_BRAND
        if (trimmed in PRESET_KEYS) return trimmed
        return LEGACY_PRESET_MAP[trimmed] ?: trimmed
    }

    /** Resolves a preset key to the localized display/advertised name, or returns custom names as-is. */
    fun resolveName(
        keyOrCustom: String,
        locale: Locale = Locale.getDefault(),
        debugBuild: Boolean = com.weenas.castbay.BuildConfig.DEBUG
    ): String {
        val isHant = locale.language == "zh" &&
            (locale.script.equals("Hant", ignoreCase = true) || locale.country in TRADITIONAL_CHINESE_REGIONS)
        return when (keyOrCustom) {
            PRESET_BRAND -> initialName(locale, debugBuild)
            PRESET_LIVING_ROOM -> when {
                locale.language == "ja" -> "リビング"
                locale.language != "zh" -> "Living Room"
                isHant -> "客廳"
                else -> "客厅"
            }
            PRESET_MASTER_BEDROOM -> when {
                locale.language == "ja" -> "主寝室"
                locale.language != "zh" -> "Master Bedroom"
                isHant -> "主臥"
                else -> "主卧"
            }
            PRESET_SECOND_BEDROOM -> when {
                locale.language == "ja" -> "寝室2"
                locale.language != "zh" -> "Second Bedroom"
                isHant -> "次臥"
                else -> "次卧"
            }
            PRESET_STUDY -> when {
                locale.language == "ja" -> "書斎"
                locale.language != "zh" -> "Study"
                isHant -> "書房"
                else -> "书房"
            }
            PRESET_OUTDOOR -> when {
                locale.language == "ja" -> "屋外"
                locale.language != "zh" -> "Outdoor"
                isHant -> "戶外"
                else -> "户外"
            }
            else -> keyOrCustom.trim().ifBlank { initialName(locale, debugBuild) }
        }
    }

    /** Default name for a genuinely new installation, based on the device locale. */
    fun initialName(locale: Locale, debugBuild: Boolean = false): String {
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
