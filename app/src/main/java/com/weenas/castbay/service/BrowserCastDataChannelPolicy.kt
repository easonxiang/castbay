package com.weenas.castbay.service

internal object BrowserCastDataChannelPolicy {
    enum class Kind { SCREEN_METADATA, PHOTO, IGNORE }

    fun classify(label: String): Kind = when (label) {
        "castbay-screen-metadata" -> Kind.SCREEN_METADATA
        "castbay-photo-v1" -> Kind.PHOTO
        "castbay-file-space-v1" -> Kind.IGNORE
        else -> Kind.IGNORE
    }
}
