package com.weenas.castbay.service

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.ParcelFileDescriptor
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.util.Base64
import org.json.JSONObject
import java.io.RandomAccessFile
import java.util.Locale

/** Ordered, acknowledged DataChannel transfers. Control messages are bounded before decoding. */
internal class BrowserFileSpaceProtocol(
    context: Context,
    private val owner: () -> String?,
    private val send: (ByteArray, Boolean) -> Boolean,
    private val changed: () -> Unit
) {
    private val store = BrowserFileSpace.get(context)
    private var upload: Upload? = null
    private var download: Download? = null

    private data class Upload(val transfer: String, val reservation: BrowserFileSpace.Reservation,
        val name: String, val mime: String, val hash: String, var sequence: Int = 0, var bytes: Long = 0)
    private data class Download(val transfer: String, val owner: String, val entry: BrowserFileSpace.Entry,
        val hash: String, var sequence: Int = 0, var bytes: Long = 0)

    @Synchronized
    fun close() {
        upload?.let { store.abort(it.reservation) }
        upload = null
        download = null
    }

    @Synchronized
    fun text(raw: String) {
        if (raw.length > 14_000) return
        val m = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val id = m.optString("transferId")
        if (!BrowserFileSpace.isId(id)) return
        val who = owner() ?: return error(id, "not_authorized")
        try {
            when (m.optString("type")) {
                "space-start" -> {
                    close()
                    val mime = m.optString("contentType").lowercase(Locale.ROOT)
                    val name = m.optString("name").replace(Regex("[\\\\/\\u0000-\\u001f\\u007f]"), "_").trim().take(120)
                    val size = m.optLong("size", -1)
                    val hash = m.optString("checksum")
                    require(name.isNotBlank() && mime in TYPES && hash.matches(Regex("[a-f0-9]{64}"))) { "invalid_metadata" }
                    val thumb = runCatching { Base64.decode(m.optString("thumbnail"), Base64.NO_WRAP) }.getOrElse { throw IllegalArgumentException("invalid_metadata") }
                    require(thumb.size <= BrowserFileSpace.MAX_THUMB && (thumb.isEmpty() || validThumbnail(thumb))) { "invalid_thumbnail" }
                    val reservation = store.reserve(who, size, thumb)
                    upload = Upload(id, reservation, name, mime, hash)
                    reply("space-ready", id)
                }
                "space-end" -> {
                    val u = upload?.takeIf { it.transfer == id && it.reservation.owner == who } ?: throw IllegalArgumentException("no_transfer")
                    require(u.bytes == u.reservation.size && BrowserFileSpace.checksum(u.reservation.file) == u.hash) { "checksum_mismatch" }
                    require(validContent(u.reservation.file, u.mime)) { "unsupported_codec" }
                    val entry = store.commit(u.reservation, u.name, u.mime)
                    upload = null
                    reply("space-stored", id, "fileId" to entry.id)
                    changed()
                }
                "space-thumbnail" -> {
                    val entry = store.get(who, m.optString("fileId")) ?: throw IllegalArgumentException("not_found")
                    val data = entry.thumbnail?.readBytes() ?: ByteArray(0)
                    reply("space-thumbnail-result", id, "fileId" to entry.id, "data" to Base64.encodeToString(data, Base64.NO_WRAP))
                }
                "space-cancel" -> { close(); reply("space-cancelled", id) }
                "file.download" -> {
                    close()
                    val entry = store.get(who, m.optString("fileId")) ?: throw IllegalArgumentException("not_found")
                    val hash = BrowserFileSpace.checksum(entry.file)
                    download = Download(id, who, entry, hash)
                    reply("space-download-start", id, "name" to entry.name, "size" to entry.size,
                        "contentType" to entry.mime, "checksum" to hash)
                    sendDownloadWindow()
                }
                "space-download-ack" -> {
                    val d = download?.takeIf { it.transfer == id } ?: return
                    require(who == d.owner && store.get(who, d.entry.id) != null) { "not_authorized" }
                    require(m.optInt("nextSequence", -1) == d.sequence) { "invalid_sequence" }
                    if (d.bytes == d.entry.size) {
                        reply("space-download-end", id)
                        download = null
                    } else sendDownloadWindow()
                }
                "space-download-cancel" -> download = null
            }
        } catch (e: Exception) {
            close()
            error(id, e.message?.takeIf { it in ERRORS } ?: "storage_unavailable")
        }
    }

    @Synchronized
    fun binary(frame: ByteArray) {
        val u = upload ?: return
        if (owner() != u.reservation.owner) { close(); return error(u.transfer, "not_authorized") }
        if (frame.size !in 5..(CHUNK + 4)) { close(); return error(u.transfer, "invalid_chunk") }
        val seq = java.nio.ByteBuffer.wrap(frame, 0, 4).int
        val expected = minOf(CHUNK.toLong(), u.reservation.size - u.bytes)
        if (seq != u.sequence || expected <= 0 || frame.size - 4 != expected.toInt()) {
            close(); return error(u.transfer, "invalid_chunk")
        }
        try {
            store.touch(u.reservation)
            RandomAccessFile(u.reservation.file, "rw").use { it.seek(u.bytes); it.write(frame, 4, frame.size - 4) }
            u.bytes += frame.size - 4
            u.sequence++
            if (u.sequence % WINDOW == 0 || u.bytes == u.reservation.size)
                reply("space-ack", u.transfer, "nextSequence" to u.sequence, "receivedBytes" to u.bytes)
        } catch (_: Exception) { close(); error(u.transfer, "storage_unavailable") }
    }

    private fun sendDownloadWindow() {
        val d = download ?: return
        if (owner() != d.owner || store.get(d.owner, d.entry.id) == null) { close(); return }
        RandomAccessFile(d.entry.file, "r").use { f ->
            f.seek(d.bytes)
            repeat(WINDOW) {
                if (d.bytes >= d.entry.size) return
                val count = minOf(CHUNK.toLong(), d.entry.size - d.bytes).toInt()
                val frame = ByteArray(count + 4)
                java.nio.ByteBuffer.wrap(frame).putInt(d.sequence)
                f.readFully(frame, 4, count)
                check(send(frame, true)) { "channel_closed" }
                d.bytes += count
                d.sequence++
            }
        }
    }

    private fun reply(type: String, id: String, vararg fields: Pair<String, Any>) {
        val msg = JSONObject().put("type", type).put("transferId", id)
        fields.forEach { (k, v) -> msg.put(k, v) }
        send(msg.toString().toByteArray(Charsets.UTF_8), false)
    }
    private fun error(id: String, reason: String) = reply("space-error", id, "reason" to reason)

    private fun validThumbnail(bytes: ByteArray): Boolean {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return options.outMimeType == "image/jpeg" && options.outWidth in 1..256 && options.outHeight in 1..256
    }

    private fun validContent(file: java.io.File, mime: String): Boolean = runCatching {
        val header = ByteArray(12)
        val n = file.inputStream().use { it.read(header) }
        fun starts(vararg bytes: Int) = n >= bytes.size && bytes.indices.all { (header[it].toInt() and 255) == bytes[it] }
        fun ascii(offset: Int, text: String) = n >= offset + text.length && String(header, offset, text.length, Charsets.US_ASCII) == text
        when (mime) {
            "image/jpeg" -> starts(255, 216, 255) && imageValid(file)
            "image/png" -> starts(137,80,78,71,13,10,26,10) && imageValid(file)
            "image/webp" -> ascii(0, "RIFF") && ascii(8, "WEBP") && imageValid(file)
            "image/gif" -> (ascii(0, "GIF87a") || ascii(0, "GIF89a")) && imageValid(file)
            "application/pdf" -> {
                val prefix = ByteArray(1024)
                val count = file.inputStream().use { it.read(prefix) }
                if (count < 5 || !String(prefix, 0, count, Charsets.US_ASCII).contains("%PDF-")) false
                else ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { it.pageCount > 0 }
                }
            }
            "video/mp4" -> ascii(4, "ftyp") && mediaValid(file, true)
            "audio/mpeg" -> (ascii(0, "ID3") || starts(255, 251) || starts(255, 243) || starts(255, 242)) && mediaValid(file, false)
            "audio/aac" -> ((n >= 2 && (header[0].toInt() and 255) == 255 && (header[1].toInt() and 0xf6) == 0xf0) || ascii(4, "ftyp")) && mediaValid(file, false)
            "audio/flac" -> ascii(0, "fLaC") && mediaValid(file, false)
            else -> false
        }
    }.getOrDefault(false)

    private fun imageValid(file: java.io.File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth !in 1..16384 || o.outHeight !in 1..16384) return false
        val sample = maxOf(1, maxOf(o.outWidth, o.outHeight) / 256)
        val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        return decoded?.let { it.recycle(); true } ?: false
    }
    private fun mediaValid(file: java.io.File, video: Boolean): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.path)
            val formats = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            val videoFormats = formats.filter { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            if (video != videoFormats.isNotEmpty()) return false
            if (!video && formats.none { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }) return false
            videoFormats.all { format ->
                val type = format.getString(MediaFormat.KEY_MIME) ?: return@all false
                if (type !in setOf("video/avc", "video/hevc")) return@all false
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
                    !codec.isEncoder && (if (Build.VERSION.SDK_INT >= 29) codec.isHardwareAccelerated else
                        !codec.name.lowercase(Locale.ROOT).let { it.startsWith("omx.google") || it.startsWith("c2.android") || it.contains("software") }) &&
                        runCatching { codec.getCapabilitiesForType(type).isFormatSupported(format) }.getOrDefault(false)
                }
            }
        } finally { extractor.release() }
    }

    companion object {
        const val CHUNK = 16 * 1024
        const val WINDOW = 8
        val TYPES = setOf("image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf",
            "video/mp4", "audio/mpeg", "audio/aac", "audio/flac")
        private val ERRORS = setOf("invalid_metadata", "invalid_thumbnail", "quota_exceeded", "total_quota_exceeded",
            "storage_low", "storage_unavailable", "checksum_mismatch", "incomplete", "unsupported_codec",
            "not_authorized", "not_found", "no_transfer", "invalid_chunk", "invalid_sequence", "channel_closed")
    }
}
