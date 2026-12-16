package com.weenas.castbay.service

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import android.util.Log
import org.json.JSONObject

/** Strict receiver for the versioned browser file WebRTC DataChannel protocol. */
internal class BrowserPhotoTransfer(
    private val cacheDir: File,
    private val senderName: () -> String,
    private val onState: (BrowserPhotoTransferState) -> Unit,
    private val validateFile: ((File, String) -> Boolean)? = null
) {
    private var transfer: Transfer? = null

    @Synchronized
    fun handleText(text: String): String? {
        if (text.length > MAX_CONTROL_CHARS) return null
        val message = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val type = message.optString("type")
        val id = message.optString("transferId")
        if (type in setOf("file-start", "file-end", "file-cancel")) {
            Log.d(TAG, "Browser file control received: type=$type, chars=${text.length}")
        }
        return when (type) {
            "file-start" -> start(message)
            "file-end" -> finish(id)
            "file-cancel" -> cancel(id)
            else -> null
        }
    }

    @Synchronized
    fun handleBinary(frame: ByteArray): String? {
        val active = transfer ?: return null
        if (frame.size <= 4 || frame.size > CHUNK_BYTES + 4) {
            Log.w(TAG, "Browser file frame rejected: bytes=${frame.size}, max=${CHUNK_BYTES + 4}")
            return fail(active, "invalid_chunk")
        }
        val sequence = ((frame[0].toInt() and 0xff) shl 24) or
            ((frame[1].toInt() and 0xff) shl 16) or
            ((frame[2].toInt() and 0xff) shl 8) or
            (frame[3].toInt() and 0xff)
        if (sequence != active.nextSequence || sequence >= active.totalChunks) {
            Log.w(TAG, "Browser file sequence rejected: sequence=$sequence, expected=${active.nextSequence}, chunks=${active.totalChunks}")
            return fail(active, "invalid_sequence")
        }
        val payloadSize = frame.size - 4
        val expected = if (sequence == active.totalChunks - 1) {
            active.size - sequence * CHUNK_BYTES
        } else {
            CHUNK_BYTES.toLong()
        }
        if (payloadSize.toLong() != expected) {
            Log.w(TAG, "Browser file chunk length rejected: sequence=$sequence, payload=$payloadSize, expected=$expected, frame=${frame.size}")
            return fail(active, "invalid_chunk_length")
        }
        runCatching {
            RandomAccessFile(active.file, "rw").use { file ->
                file.seek(active.receivedBytes)
                file.write(frame, 4, payloadSize)
            }
        }.onFailure { return fail(active, "write_failed") }
        active.receivedBytes += payloadSize
        active.nextSequence++
        onState(BrowserPhotoTransferState(
            phase = BrowserPhotoTransferState.Phase.RECEIVING,
            fileName = active.name,
            senderName = senderName(),
            receivedBytes = active.receivedBytes,
            totalBytes = active.size
        ))
        if (active.nextSequence % ACK_WINDOW == 0 || active.nextSequence == active.totalChunks) {
            Log.d(TAG, "Browser file ACK: chunks=${active.nextSequence}/${active.totalChunks}, bytes=${active.receivedBytes}/${active.size}")
            return JSONObject().put("type", "file-ack").put("transferId", active.id)
                .put("nextSequence", active.nextSequence).put("receivedBytes", active.receivedBytes).toString()
        }
        return null
    }

    @Synchronized
    fun clear() {
        transfer?.file?.delete()
        transfer = null
        onState(BrowserPhotoTransferState())
    }

    @Synchronized
    fun cancelCurrent(): String? {
        val active = transfer ?: return null
        active.file.delete()
        transfer = null
        onState(BrowserPhotoTransferState())
        return JSONObject().put("type", "file-cancelled").put("transferId", active.id).toString()
    }

    private fun start(message: JSONObject): String? {
        clear()
        val id = message.optString("transferId")
        val name = sanitizeName(message.optString("name"))
        val mime = message.optString("contentType").lowercase(Locale.ROOT)
        val size = message.optLong("size", -1)
        val totalChunks = message.optInt("totalChunks", -1)
        val checksum = message.optString("checksum").lowercase(Locale.ROOT)
        val expectedChunks = if (size > 0) ((size + CHUNK_BYTES - 1) / CHUNK_BYTES).toInt() else -1
        if (message.optInt("version") != 1 || !id.matches(Regex("[0-9a-fA-F-]{36}")) ||
            totalChunks != expectedChunks || !checksum.matches(Regex("[0-9a-f]{64}"))) {
            return reject(id, "invalid_metadata")
        }
        if (mime !in FILE_TYPES || !hasMatchingExtension(name, mime)) return reject(id, "unsupported_type")
        if (size !in 1L..MAX_FILE_BYTES) return reject(id, "file_too_large")
        if (!cacheDir.exists() && !cacheDir.mkdirs()) return reject(id, "storage_unavailable")
        val file = File.createTempFile("browser-file-", ".part", cacheDir)
        transfer = Transfer(id, name, mime, size, totalChunks, checksum, file)
        Log.i(TAG, "Browser file transfer accepted: mime=$mime, bytes=$size, chunks=$totalChunks")
        onState(BrowserPhotoTransferState(
            phase = BrowserPhotoTransferState.Phase.RECEIVING,
            fileName = name,
            senderName = senderName(),
            receivedBytes = 0,
            totalBytes = size,
            contentType = mime
        ))
        return null
    }

    private fun finish(id: String): String {
        val active = transfer ?: return error(id, "no_transfer")
        if (id != active.id || active.receivedBytes != active.size || active.nextSequence != active.totalChunks) {
            return fail(active, "incomplete")
        }
        val actual = runCatching { sha256(active.file) }.getOrElse { return fail(active, "read_failed") }
        if (actual != active.checksum) return fail(active, "checksum_mismatch")
        if (!runCatching { validateFile?.invoke(active.file, active.mime) ?: hasValidFileHeader(active.file, active.mime) }
                .getOrDefault(false)) return fail(active, "invalid_file")
        transfer = null
        Log.i(TAG, "Browser file transfer verified: mime=${active.mime}, bytes=${active.size}")
        onState(BrowserPhotoTransferState(
            phase = BrowserPhotoTransferState.Phase.COMPLETE,
            fileName = active.name,
            senderName = senderName(),
            receivedBytes = active.size,
            totalBytes = active.size,
            completedFile = active.file,
            contentType = active.mime
        ))
        return JSONObject().put("type", "file-received").put("transferId", id).toString()
    }

    private fun cancel(id: String): String {
        val active = transfer
        if (active != null && active.id == id) {
            active.file.delete()
            transfer = null
            onState(BrowserPhotoTransferState())
        }
        return JSONObject().put("type", "file-cancelled").put("transferId", id).toString()
    }

    private fun fail(active: Transfer, reason: String): String {
        Log.w(TAG, "Browser file transfer rejected: reason=$reason, received=${active.receivedBytes}/${active.size}")
        active.file.delete()
        transfer = null
        onState(BrowserPhotoTransferState())
        return error(active.id, reason)
    }

    private fun reject(id: String, reason: String): String {
        Log.w(TAG, "Browser file transfer rejected: reason=$reason")
        return error(id, reason)
    }

    private fun error(id: String, reason: String) = JSONObject().put("type", "file-error")
        .put("transferId", id).put("reason", reason).toString()

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeName(value: String): String = value.replace(Regex("[\\\\/\\u0000-\\u001f\\u007f]"), "_")
        .trim().take(120).ifBlank { "photo" }

    private fun hasMatchingExtension(name: String, mime: String): Boolean =
        EXTENSIONS.getValue(mime).any { name.lowercase(Locale.ROOT).endsWith(it) }

    private fun hasValidFileHeader(file: File, mime: String): Boolean {
        val header = ByteArray(12)
        val count = file.inputStream().use { it.read(header) }
        return when (mime) {
            "image/png" -> count >= 8 && header.copyOfRange(0, 8).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
            "image/jpeg" -> count >= 3 && header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() && header[2] == 0xff.toByte()
            "image/webp" -> count == 12 && String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(header, 8, 4, Charsets.US_ASCII) == "WEBP"
            "application/pdf" -> {
                val prefix = ByteArray(1024)
                val read = file.inputStream().use { it.read(prefix) }
                read >= 5 && String(prefix, 0, read, Charsets.US_ASCII).contains("%PDF-")
            }
            else -> false
        }
    }

    private data class Transfer(
        val id: String, val name: String, val mime: String, val size: Long,
        val totalChunks: Int, val checksum: String, val file: File,
        var receivedBytes: Long = 0, var nextSequence: Int = 0
    )

    companion object {
        private const val TAG = "BrowserPhotoTransfer"
        const val MAX_FILE_BYTES = 20L * 1024 * 1024
        const val MAX_PHOTO_BYTES = MAX_FILE_BYTES
        const val CHUNK_BYTES = 16 * 1024
        const val ACK_WINDOW = 8
        const val MAX_CONTROL_CHARS = 2048
        val FILE_TYPES = setOf("image/jpeg", "image/png", "image/webp", "application/pdf")
        private val EXTENSIONS = mapOf(
            "image/jpeg" to listOf(".jpg", ".jpeg"),
            "image/png" to listOf(".png"),
            "image/webp" to listOf(".webp"),
            "application/pdf" to listOf(".pdf")
        )
    }
}

data class BrowserPhotoTransferState(
    val phase: Phase = Phase.IDLE,
    val fileName: String = "",
    val senderName: String = "",
    val receivedBytes: Long = 0,
    val totalBytes: Long = 0,
    val completedFile: File? = null,
    val bitmap: android.graphics.Bitmap? = null,
    val contentType: String = "",
    val pdfPageIndex: Int = 0,
    val pdfPageCount: Int = 0,
    val localFile: File? = null
) {
    enum class Phase { IDLE, RECEIVING, COMPLETE }
}
