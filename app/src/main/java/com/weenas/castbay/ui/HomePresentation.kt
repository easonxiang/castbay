package com.weenas.castbay.ui

import com.weenas.castbay.service.NetworkStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The home layout is selected from the configured window, without a second measure pass. */
enum class HomeLayoutMode { WIDE, NARROW }

fun homeLayoutMode(widthDp: Int): HomeLayoutMode =
    if (widthDp >= 840) HomeLayoutMode.WIDE else HomeLayoutMode.NARROW

fun formatPairingCode(code: String): String =
    if (code.length == 6 && code.all(Char::isDigit)) "${code.substring(0, 3)} ${code.substring(3)}" else code

fun formatHomeClock(time: Date, is24Hour: Boolean, locale: Locale): String =
    SimpleDateFormat(if (is24Hour) "H:mm" else "h:mm", locale).format(time)

enum class NetworkSettingsTarget {
    XIAOMI_ETHERNET,
    XIAOMI_WIFI,
    ANDROID_TV_NETWORK,
    WIFI_SETTINGS,
    SYSTEM_SETTINGS,
    TCL_SETTINGS
}

fun networkSettingsTargets(type: NetworkStatus.Type): List<NetworkSettingsTarget> = buildList {
    if (type == NetworkStatus.Type.ETHERNET) add(NetworkSettingsTarget.XIAOMI_ETHERNET)
    if (type == NetworkStatus.Type.WIFI) add(NetworkSettingsTarget.XIAOMI_WIFI)
    add(NetworkSettingsTarget.ANDROID_TV_NETWORK)
    add(NetworkSettingsTarget.WIFI_SETTINGS)
    add(NetworkSettingsTarget.SYSTEM_SETTINGS)
    add(NetworkSettingsTarget.TCL_SETTINGS)
}
