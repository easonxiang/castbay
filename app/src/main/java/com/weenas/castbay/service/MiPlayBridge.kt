package com.weenas.castbay.service

import com.weenas.miconnect.MiPlayReceiver

/** Pure mapping helpers between CastBay's playback state/controls and `miconnect`. */
internal object MiPlayBridge {
    fun toRemoteCommand(
        command: DacpClient.Command,
        isPlaying: Boolean
    ): MiPlayReceiver.RemoteCommand? = when (command) {
        DacpClient.Command.PLAY -> MiPlayReceiver.RemoteCommand.PLAY
        DacpClient.Command.PAUSE -> MiPlayReceiver.RemoteCommand.PAUSE
        DacpClient.Command.PLAY_PAUSE ->
            if (isPlaying) MiPlayReceiver.RemoteCommand.PAUSE else MiPlayReceiver.RemoteCommand.PLAY
        DacpClient.Command.PREVIOUS -> MiPlayReceiver.RemoteCommand.PREVIOUS
        DacpClient.Command.NEXT -> MiPlayReceiver.RemoteCommand.NEXT
    }

    fun applyMetadata(
        current: NowPlaying,
        title: String?,
        artist: String?,
        album: String?,
        coverArt: ByteArray?,
        durationMs: Long,
        nowElapsedMs: Long
    ): NowPlaying {
        val trackChanged = title != current.title || artist != current.artist || album != current.album
        val resolvedCover = coverArt ?: if (trackChanged) null else current.coverArt
        val resolvedDuration = if (durationMs > 0L) durationMs / 1000.0 else if (trackChanged) 0.0 else current.durationSec
        return current.copy(
            title = title,
            artist = artist,
            album = album,
            coverArt = resolvedCover,
            durationSec = resolvedDuration,
            positionSec = if (trackChanged) 0.0 else current.positionSec,
            positionAtMs = if (trackChanged) nowElapsedMs else current.positionAtMs
        )
    }

    fun applyPosition(current: NowPlaying, positionMs: Long, nowElapsedMs: Long): NowPlaying =
        current.copy(
            positionSec = (positionMs / 1000.0).coerceAtLeast(0.0),
            positionAtMs = nowElapsedMs
        )

    /**
     * Returns true when incoming AirPlay PCM audio should switch the UI into audio-only
     * streaming (e.g. from Connecting, from Discovering after a takeover, or over DLNA),
     * without clobbering active AirPlay mirroring or other reserved sources.
     */
    fun shouldEnterAirPlayAudioStreaming(
        currentState: AirPlayConnectionState,
        videoSourceIsDlna: Boolean,
        miPlayReserved: Boolean,
        desktopCasting: Boolean,
        browserCasting: Boolean
    ): Boolean {
        if (miPlayReserved || desktopCasting || browserCasting) return false
        return currentState == AirPlayConnectionState.Connecting ||
            currentState == AirPlayConnectionState.Discovering ||
            videoSourceIsDlna
    }
}

/** Infers playback state transitions when a sender keeps the PCM stream open with silence. */
internal class MiPlayPcmActivityDetector(
    private val signalPeakThreshold: Int = DEFAULT_SIGNAL_PEAK_THRESHOLD,
    private val silenceDurationMs: Long = DEFAULT_SILENCE_DURATION_MS,
    private val resumeDurationMs: Long = DEFAULT_RESUME_DURATION_MS
) {
    enum class Transition { PLAYING, PAUSED }

    private var hasHeardAudio = false
    private var audibleSinceMs = 0L
    private var silentSinceMs = 0L

    fun onPcm(pcm: ByteArray, nowMs: Long, currentlyPlaying: Boolean): Transition? {
        if (hasSignal(pcm)) {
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
        const val SAMPLE_STRIDE_BYTES = 16
    }
}
