package com.weenas.castbay.miplay

/** Infers MiPlay playback transitions when the sender leaves the PCM stream open and outputs silence. */
internal class MiPlayPcmActivityDetector(
    private val signalPeakThreshold: Int = DEFAULT_SIGNAL_PEAK_THRESHOLD,
    private val silenceDurationMs: Long = DEFAULT_SILENCE_DURATION_MS,
    private val resumeDurationMs: Long = DEFAULT_RESUME_DURATION_MS
) {
    enum class Transition { PLAYING, PAUSED }

    private var hasHeardAudio = false
    private var audibleSinceMs = 0L
    private var silentSinceMs = 0L

    /** Returns a transition only after sustained audible PCM or sustained silence. */
    fun onPcm(pcm: ByteArray, nowMs: Long, currentlyPlaying: Boolean): Transition? {
        val hasSignal = hasSignal(pcm)
        if (hasSignal) {
            hasHeardAudio = true
            silentSinceMs = 0L
            if (currentlyPlaying) {
                audibleSinceMs = 0L
                return null
            }
            if (audibleSinceMs == 0L) audibleSinceMs = nowMs
            return if (nowMs - audibleSinceMs >= resumeDurationMs) {
                audibleSinceMs = 0L
                Transition.PLAYING
            } else null
        }

        audibleSinceMs = 0L
        if (!currentlyPlaying || !hasHeardAudio) {
            silentSinceMs = 0L
            return null
        }
        if (silentSinceMs == 0L) silentSinceMs = nowMs
        return if (nowMs - silentSinceMs >= silenceDurationMs) {
            silentSinceMs = 0L
            Transition.PAUSED
        } else null
    }

    fun reset() {
        hasHeardAudio = false
        audibleSinceMs = 0L
        silentSinceMs = 0L
    }

    private fun hasSignal(pcm: ByteArray): Boolean {
        var offset = 0
        while (offset + 1 < pcm.size) {
            val sample = ((pcm[offset + 1].toInt() shl 8) or (pcm[offset].toInt() and 0xff)).toShort().toInt()
            if (kotlin.math.abs(sample) >= signalPeakThreshold) return true
            offset += SAMPLE_STRIDE_BYTES
        }
        return false
    }

    private companion object {
        const val DEFAULT_SIGNAL_PEAK_THRESHOLD = 384
        const val DEFAULT_SILENCE_DURATION_MS = 2_000L
        const val DEFAULT_RESUME_DURATION_MS = 750L
        const val SAMPLE_STRIDE_BYTES = 16 // Sample every eighth 16-bit PCM value.
    }
}
