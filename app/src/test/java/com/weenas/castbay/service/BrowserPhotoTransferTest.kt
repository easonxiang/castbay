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
    fun acceptsAndChecksumsPhotoLargerThanTwoMiBAcrossManyWindows() {
        val dir = createTempDirectory("browser-large-photo-test").toFile()
        val data = ByteArray(2_521_533) { ((it * 31) % 251).toByte() }.also {
            byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a).copyInto(it)
        }
        var state = BrowserPhotoTransferState()
        val receiver = BrowserPhotoTransfer(dir, { "Sender" }, { state = it }, { _, _ -> true })
        val id = UUID.randomUUID().toString()
        assertNull(receiver.handleText(metadata(id, data)))
        var acknowledgements = 0
        val totalChunks = (data.size + BrowserPhotoTransfer.CHUNK_BYTES - 1) / BrowserPhotoTransfer.CHUNK_BYTES
        for (sequence in 0 until totalChunks) {
            val start = sequence * BrowserPhotoTransfer.CHUNK_BYTES
            val end = minOf(start + BrowserPhotoTransfer.CHUNK_BYTES, data.size)
            val reply = receiver.handleBinary(frame(sequence, data.copyOfRange(start, end)))
            if (sequence % BrowserPhotoTransfer.ACK_WINDOW == BrowserPhotoTransfer.ACK_WINDOW - 1 || sequence == totalChunks - 1) {
                val ack = JSONObject(reply!!)
                assertEquals("file-ack", ack.getString("type"))
                assertEquals((sequence + 1).toLong(), ack.getLong("nextSequence"))
                acknowledgements++
            } else {
                assertNull("unexpected reply at sequence=$sequence: $reply", reply)
            }
        }
        assertTrue(acknowledgements > 1)
        val result = JSONObject(receiver.handleText(JSONObject().put("type", "file-end").put("transferId", id).toString())!!)
        assertEquals("file-received", result.getString("type"))
        assertEquals(data.size.toLong(), state.receivedBytes)
        assertEquals(BrowserPhotoTransferState.Phase.COMPLETE, state.phase)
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

    @Test
    fun clearingOldSessionDeletesPartialPhotoAndAllowsNextTransfer() {
        val dir = createTempDirectory("browser-photo-reconnect-test").toFile()
        var state = BrowserPhotoTransferState()
        val receiver = BrowserPhotoTransfer(dir, { "Sender" }, { state = it })
        val oldId = UUID.randomUUID().toString()
        val firstPhoto = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        receiver.handleText(metadata(oldId, firstPhoto))
        assertEquals(1, dir.listFiles()?.size)

        receiver.clear()

        assertEquals(0, dir.listFiles()?.size)
        assertEquals(BrowserPhotoTransferState.Phase.IDLE, state.phase)
        val nextId = UUID.randomUUID().toString()
        receiver.handleText(metadata(nextId, firstPhoto))
        assertEquals("file-ack", JSONObject(receiver.handleBinary(frame(0, firstPhoto))!!).getString("type"))
        assertEquals("file-received", JSONObject(receiver.handleText(JSONObject()
            .put("type", "file-end").put("transferId", nextId).toString())!!).getString("type"))
        dir.deleteRecursively()
    }

    private fun metadata(id: String, bytes: ByteArray, name: String = "photo.png", mime: String = "image/png"): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return JSONObject().put("type", "file-start").put("version", 1).put("transferId", id)
            .put("name", name).put("contentType", mime).put("size", bytes.size)
            .put("totalChunks", (bytes.size + BrowserPhotoTransfer.CHUNK_BYTES - 1) / BrowserPhotoTransfer.CHUNK_BYTES)
            .put("checksum", digest).toString()
    }

    private fun frame(sequence: Int, data: ByteArray): ByteArray = ByteArray(4 + data.size).also { frame ->
        frame[0] = (sequence ushr 24).toByte()
        frame[1] = (sequence ushr 16).toByte()
        frame[2] = (sequence ushr 8).toByte()
        frame[3] = sequence.toByte()
        data.copyInto(frame, 4)
    }
}
