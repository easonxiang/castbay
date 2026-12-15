package com.weenas.castbay.service

/** Decides when a cast should bring CastBay to the screen. */
internal object CastScreenPolicy {
    fun isPicture(stream: StreamInfo): Boolean = stream.isMirroring || stream.isVideoPlayback

    fun isCast(stream: StreamInfo): Boolean = isPicture(stream) || stream.isAudioOnly

    /** Track all cast sessions (mirroring, video, and audio). */
    fun isDisplayCast(stream: StreamInfo, @Suppress("UNUSED_PARAMETER") screenInteractive: Boolean): Boolean =
        isCast(stream)

    /** Every cast wakes a sleeping TV; on a lit TV, any cast follows the openOnCast setting. */
    fun shouldOpen(stream: StreamInfo, screenInteractive: Boolean, openOnCast: Boolean): Boolean =
        isCast(stream) && (!screenInteractive || openOnCast)

    fun shouldHint(stream: StreamInfo, screenInteractive: Boolean, openOnCast: Boolean): Boolean =
        isCast(stream) && screenInteractive && !openOnCast
}
