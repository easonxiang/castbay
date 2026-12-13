package com.weenas.castbay.util

import java.util.Locale

/**
 * One line that says how a screen-mirroring session went, written when it ends: reports of
 * "the phone stops mirroring after a few seconds" otherwise say only "sender disconnected"
 * (CB-928HM8), without telling a decoder that never got going from a sender that left early.
 */
object SessionSummary {
    data class FrameTimingPercentiles(val sampleCount: Int, val medianMs: Double?, val p90Ms: Double?, val p99Ms: Double?)

    fun frameTimingPercentiles(samplesMs: List<Double>): FrameTimingPercentiles {
        if (samplesMs.isEmpty()) return FrameTimingPercentiles(0, null, null, null)
        val sorted = samplesMs.filter { it.isFinite() && it >= 0.0 }.sorted()
        if (sorted.isEmpty()) return FrameTimingPercentiles(0, null, null, null)
        fun percentile(p: Double): Double = sorted[(kotlin.math.ceil(p * sorted.size).toInt() - 1).coerceAtLeast(0)]
        val median = if (sorted.size % 2 == 0) {
            (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        } else {
            percentile(0.50)
        }
        return FrameTimingPercentiles(sorted.size, median, percentile(0.90), percentile(0.99))
    }

    fun playback(frameTimings: FrameTimingPercentiles): String =
        "Video playback ended; ${frameTimingDescription(frameTimings)}"

    fun video(
        seconds: Double,
        codec: String,
        width: Int,
        height: Int,
        decoder: String?,
        received: Long,
        bytes: Long,
        rendered: Long,
        dropped: Long,
        keyFrames: Int,
        longestKeyGap: Int,
        frameTimings: FrameTimingPercentiles = frameTimingPercentiles(emptyList()),
    ): String = buildString {
        append(String.format(Locale.US, "Mirroring ended after %.1f s: %s", seconds, codec))
        if (width > 0 && height > 0) append(" ${width}x$height")
        append(" on ${decoder ?: "no decoder"}; $received frames received (${size(bytes)}), $rendered shown, $dropped dropped")
        append("; $keyFrames key frames")
        if (keyFrames > 1) append(", longest gap $longestKeyGap frames")
        append("; ${frameTimingDescription(frameTimings)}")
    }

    private fun frameTimingDescription(frameTimings: FrameTimingPercentiles): String = buildString {
        append("frame time ")
        if (frameTimings.sampleCount == 0) {
            append("no data (0 samples)")
        } else {
            append(String.format(Locale.US, "median %.1f ms, p90 %.1f ms, p99 %.1f ms (%d samples)",
                frameTimings.medianMs, frameTimings.p90Ms, frameTimings.p99Ms, frameTimings.sampleCount))
        }
    }

    private fun size(bytes: Long): String =
        if (bytes >= 1 shl 20) String.format(Locale.US, "%.1f MB", bytes / 1048576.0) else "${bytes / 1024} KB"
}
