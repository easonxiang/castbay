package com.weenas.castbay.service

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.io.path.createTempDirectory

class BrowserPhotoTransferTest {
    @Test
    fun acceptsPdfAndKeepsValidatedFileForRendering() {
        val dir = createTempDirectory("browser-pdf-test").toFile()
        var state = BrowserPhotoTransferState()
        val receiver = BrowserPhotoTransfer(dir, { "Sender" }, { state = it }, { _, mime -> mime == "application/pdf" })
        val data = "%PDF-1.7\nfixture".toByteArray()
        val id = UUID.randomUUID().toString()
        assertNull(receiver.handleText(metadata(id, data, "guide.pdf", "application/pdf")))
        assertEquals("application/pdf", state.contentType)
        val ack = JSONObject(receiver.handleBinary(frame(0, data))!!)
        assertEquals("file-ack", ack.getString("type"))
        val complete = JSONObject(receiver.handleText(JSONObject().put("type", "file-end").put("transferId", id).toString())!!)
        assertEquals("file-received", complete.getString("type"))
        assertEquals("application/pdf", state.contentType)
        assertEquals("guide.pdf", state.fileName)
        assertTrue(state.completedFile!!.exists())
        dir.deleteRecursively()
    }

    @Test
    fun rejectsPdfMimeExtensionMismatchBeforeCreatingFile() {
        val dir = createTempDirectory("browser-pdf-test").toFile()
        val receiver = BrowserPhotoTransfer(dir, { "Sender" }, {})
        val id = UUID.randomUUID().toString()
        val error = JSONObject(receiver.handleText(metadata(id, "%PDF-1.7".toByteArray(), "guide.txt", "application/pdf"))!!)
        assertEquals("file-error", error.getString("type"))
        assertFalse(dir.exists() && !dir.listFiles().isNullOrEmpty())
        dir.deleteRecursively()
    }

    @Test
    fun rejectsPdfWithIncorrectChecksumAndDeletesIt() {
        val dir = createTempDirectory("browser-pdf-test").toFile()
        var state = BrowserPhotoTransferState()
        val receiver = BrowserPhotoTransfer(dir, { "Sender" }, { state = it }, { _, _ -> true })
        val data = "%PDF-1.7\nfixture".toByteArray()
        val id = UUID.randomUUID().toString()
        val invalidChecksum = metadata(id, data, "guide.pdf", "application/pdf")
            .replace(Regex("\"checksum\":\"[a-f0-9]{64}\""), "\"checksum\":\"${"0".repeat(64)}\"")
        receiver.handleText(invalidChecksum)
        receiver.handleBinary(frame(0, data))
        val error = JSONObject(receiver.handleText(JSONObject().put("type", "file-end").put("transferId", id).toString())!!)
        assertEquals("checksum_mismatch", error.getString("reason"))
        assertEquals(BrowserPhotoTransferState.Phase.IDLE, state.phase)
        assertEquals(0, dir.listFiles()?.size ?: 0)
        dir.deleteRecursively()
    }

    @Test
    fun acceptsOrderedPhotoAndVerifiesChecksum() {
        val dir = createTempDirectory("browser-photo-test").toFile()
        var state = BrowserPhotoTransferState()
        val receiver = BrowserPhotoTransfer(dir, { "Sender" }, { state = it })
        val data = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4)
        val id = UUID.randomUUID().toString()
        assertNull(receiver.handleText(metadata(id, data)))
        assertEquals(BrowserPhotoTransferState.Phase.RECEIVING, state.phase)
        val chunkAck = receiver.handleBinary(frame(0, data))
        val ack = JSONObject(chunkAck!!)
        assertEquals("file-ack", ack.getString("type"))
        assertEquals(data.size.toLong(), ack.getLong("receivedBytes"))
        val completion = JSONObject(receiver.handleText(JSONObject().put("type", "file-end").put("transferId", id).toString())!!)
        assertEquals("file-received", completion.getString("type"))
        assertEquals(BrowserPhotoTransferState.Phase.COMPLETE, state.phase)
        assertEquals("Sender", state.senderName)
        assertNotNull(state.completedFile)
        assertTrue(state.completedFile!!.exists())
        dir.deleteRecursively()
    }

    @Test
    fun rejectsWrongSequenceAndRemovesPartialFile() {
        val dir = createTempDirectory("browser-photo-test").toFile()
        var state = BrowserPhotoTransferState()
        val receiver = BrowserPhotoTransfer(dir, { "Sender" }, { state = it })
        val data = byteArrayOf(1, 2, 3)
        val id = UUID.randomUUID().toString()
        receiver.handleText(metadata(id, data))
        val error = JSONObject(receiver.handleBinary(frame(1, data))!!)
        assertEquals("file-error", error.getString("type"))
        assertEquals(BrowserPhotoTransferState.Phase.IDLE, state.phase)
        assertEquals(0, dir.listFiles()?.size ?: 0)
        dir.deleteRecursively()
    }

    @Test
    fun rejectsOversizedMetadataBeforeCreatingFile() {
        val dir = createTempDirectory("browser-photo-test").toFile()
        val receiver = BrowserPhotoTransfer(dir, { "Sender" }, {})
        val id = UUID.randomUUID().toString()
        val message = JSONObject(metadata(id, byteArrayOf(1)))
            .put("size", BrowserPhotoTransfer.MAX_PHOTO_BYTES + 1)
            .put("totalChunks", 1281)
        val error = JSONObject(receiver.handleText(message.toString())!!)
        assertEquals("file-error", error.getString("type"))
        assertFalse(dir.exists() && !dir.listFiles().isNullOrEmpty())
        dir.deleteRecursively()
    }

    @Test
    fun cancelsAndDeletesPartialFile() {
        val dir = createTempDirectory("browser-photo-test").toFile()
        var state = BrowserPhotoTransferState()
        val receiver = BrowserPhotoTransfer(dir, { "Sender" }, { state = it })
        val id = UUID.randomUUID().toString()
        receiver.handleText(metadata(id, byteArrayOf(1, 2, 3)))
        val cancelled = JSONObject(receiver.cancelCurrent()!!)
        assertEquals("file-cancelled", cancelled.getString("type"))
        assertEquals(BrowserPhotoTransferState.Phase.IDLE, state.phase)
        assertEquals(0, dir.listFiles()?.size ?: 0)
        dir.deleteRecursively()
    }

    private fun metadata(id: String, bytes: ByteArray, name: String = "photo.png", mime: String = "image/png"): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return JSONObject().put("type", "file-start").put("version", 1).put("transferId", id)
            .put("name", name).put("contentType", mime).put("size", bytes.size)
            .put("totalChunks", 1).put("checksum", digest).toString()
    }

    private fun frame(sequence: Int, data: ByteArray): ByteArray = ByteArray(4 + data.size).also { frame ->
        frame[0] = (sequence ushr 24).toByte()
        frame[1] = (sequence ushr 16).toByte()
        frame[2] = (sequence ushr 8).toByte()
        frame[3] = sequence.toByte()
        data.copyInto(frame, 4)
    }
}
