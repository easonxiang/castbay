package com.weenas.castbay.service

/** Small, deterministic decisions for recognizing paused AirPlay audio during connection setup. */
internal object AirPlayStartupPolicy {
    const val AUDIO_CT_ALAC = 2
    const val PAUSED_AUDIO_WAIT_MS = 700L

    fun isMusicFormat(ct: Int, usingScreen: Boolean, isMedia: Boolean): Boolean =
        ct == AUDIO_CT_ALAC && !usingScreen && isMedia

    fun shouldPromotePausedMusic(
        connecting: Boolean,
        musicFormatSeen: Boolean,
        pcmReceived: Boolean
    ): Boolean = connecting && musicFormatSeen && !pcmReceived

    fun shouldShowConnectedWaiting(
        connecting: Boolean,
        audioFormatSeen: Boolean
    ): Boolean = connecting && !audioFormatSeen
}
