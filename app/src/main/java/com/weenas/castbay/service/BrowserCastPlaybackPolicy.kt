package com.weenas.castbay.service

/** Fences a queued first-frame callback when the sender stops the current cast. */
internal class BrowserCastPlaybackGate {
    private var generation = 0L
    private var started = false

    @Synchronized
    fun onFrame(): Long? {
        if (started) return null
        started = true
        return generation
    }

    @Synchronized
    fun stop() {
        generation++
        started = false
    }

    @Synchronized
    fun isCurrent(candidate: Long): Boolean = started && generation == candidate
}

internal enum class BrowserCastScaleMode {
    FILL,
    FIT;

    companion object {
        /** Fill only when the source is within 15% of a 16:9 display; otherwise preserve all content. */
        fun forFrame(width: Int, height: Int): BrowserCastScaleMode {
            if (width <= 0 || height <= 0) return FIT
            val sourceAspect = width.toDouble() / height
            val displayAspect = 16.0 / 9.0
            val relativeDifference = kotlin.math.abs(sourceAspect - displayAspect) / displayAspect
            return if (relativeDifference <= 0.15) FILL else FIT
        }
    }
}
