package com.weenas.castbay.miplay

import org.json.JSONObject

/** Holds per-sender metadata until OPEN owns the shared playback output. */
internal class MiPlayMetadataGate {
    private var opened = false
    private var pending: MiPlayMetadata? = null

    /** Returns metadata that is safe to publish now, or null while this sender is not active. */
    fun receive(metadata: MiPlayMetadata): MiPlayMetadata? {
        if (opened) return metadata
        pending = metadata
        return null
    }

    /** Marks the sender active and returns its most recent pre-OPEN metadata once. */
    fun onOpen(): MiPlayMetadata? {
        opened = true
        return pending.also { pending = null }
    }
}

internal data class MiPlayMetadata(val title: String?, val artist: String?, val album: String?)

internal object MiPlayMetadataParser {
    fun parse(root: JSONObject): MiPlayMetadata? {
        val info = root.optJSONObject("mediaInfo")
            ?: root.optJSONObject("media_info")
            ?: root
        val metadata = MiPlayMetadata(
            info.firstNonBlank("title", "mTitle"),
            info.firstNonBlank("artist", "mArtist"),
            info.firstNonBlank("album", "mAlbum")
        )
        return metadata.takeIf { it.title != null || it.artist != null || it.album != null }
    }

    private fun JSONObject.firstNonBlank(vararg keys: String): String? = keys
        .asSequence()
        .mapNotNull { key ->
            if (!has(key) || isNull(key)) null else optString(key).trim().takeIf(String::isNotEmpty)
        }
        .firstOrNull()
}
