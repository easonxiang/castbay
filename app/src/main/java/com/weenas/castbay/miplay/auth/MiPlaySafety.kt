package com.weenas.castbay.miplay.auth

import com.weenas.castbay.miplay.control.MiPlayFrame
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Clean-room MiPlay authentication helpers, implemented from the receiver protocol specification. */
object MiPlaySafety {
    private const val LEGACY_KEY = "f1f17934834ae2613699701054ef9684"

    fun legacyResponse(challenge: String): String = hmac("HmacSHA1", LEGACY_KEY.toByteArray(Charsets.US_ASCII), challenge.toByteArray(Charsets.US_ASCII))
        .joinToString("") { "%02x".format(it) }

    fun deriveAuthKey(localIp: String, localPort: Int, peerIp: String, peerPort: Int): String {
        val material = "$localIp$localPort$peerIp$peerPort".map { char ->
            if (char in '0'..'9') ('a'.code + char.code - '0'.code).toChar() else char
        }.joinToString("")
        return md5(material.toByteArray(Charsets.UTF_8))
    }

    /** A per-direction AES-CBC chain. Candidate decrypts are transactional: failed probes do not advance IV. */
    class CipherChain(private val keyText: String, initialIv: ByteArray) {
        private val key = keyText.toByteArray(Charsets.US_ASCII).copyOfRange(0, 16)
        private var iv = initialIv.copyOf()

        @Synchronized
        fun encrypt(plain: ByteArray): ByteArray {
            val pad = 16 - plain.size % 16
            val padded = plain.copyOf(plain.size + pad)
            val encrypted = aes(Cipher.ENCRYPT_MODE, key, iv, padded)
            val out = ByteArray(9 + encrypted.size)
            out[0] = 0
            out[1] = 7
            out[2] = 1
            out[3] = 0xe0.toByte()
            out[4] = pad.toByte()
            // CRC-32/MPEG-2 is little-endian in the envelope header.
            val crc = crc32Mpeg2(encrypted)
            out[5] = crc.toByte()
            out[6] = (crc ushr 8).toByte()
            out[7] = (crc ushr 16).toByte()
            out[8] = (crc ushr 24).toByte()
            encrypted.copyInto(out, 9)
            iv = encrypted.copyOfRange(encrypted.size - 16, encrypted.size)
            return out
        }

        @Synchronized
        fun decrypt(block: ByteArray): ByteArray? {
            if (block.size < 25 || block[0] != 0.toByte() || block[1] != 7.toByte() ||
                block[2] != 1.toByte() || block[3] != 0xe0.toByte()) return null
            val pad = block[4].toInt() and 0xff
            val encrypted = block.copyOfRange(9, block.size)
            if (pad !in 1..16 || encrypted.isEmpty() || encrypted.size % 16 != 0) return null
            val expected = (block[5].toInt() and 0xff) or ((block[6].toInt() and 0xff) shl 8) or
                ((block[7].toInt() and 0xff) shl 16) or ((block[8].toInt() and 0xff) shl 24)
            if (crc32Mpeg2(encrypted) != expected) return null
            val plain = try { aes(Cipher.DECRYPT_MODE, key, iv, encrypted) } catch (_: Exception) { return null }
            if (pad > plain.size || plain.takeLast(pad).any { it != 0.toByte() }) return null
            iv = encrypted.copyOfRange(encrypted.size - 16, encrypted.size)
            return plain.copyOf(plain.size - pad)
        }
    }

    data class Derived(val authKey: String, val keyIv: ByteArray, val nominalIv: ByteArray) {
        fun outbound() = CipherChain(authKey, keyIv)
        fun inbound(initialIv: ByteArray) = CipherChain(authKey, initialIv)
    }

    fun derive(localIp: String, localPort: Int, peerIp: String, peerPort: Int): Derived {
        val auth = deriveAuthKey(localIp, localPort, peerIp, peerPort)
        return Derived(auth, auth.substring(0, 16).toByteArray(Charsets.US_ASCII), auth.substring(16).toByteArray(Charsets.US_ASCII))
    }

    /** Safety envelope used by command 0x1400–0x1403. */
    fun envelope(label: String, json: ByteArray): ByteArray {
        val labelBytes = label.toByteArray(Charsets.US_ASCII)
        require(labelBytes.size in 1..255)
        return ByteArray(6 + labelBytes.size + json.size).also { out ->
            out[0] = labelBytes.size.toByte()
            labelBytes.copyInto(out, 1)
            out[1 + labelBytes.size] = 0x1e
            MiPlayFrame.putInt(out, 2 + labelBytes.size, json.size)
            json.copyInto(out, 6 + labelBytes.size)
        }
    }

    fun parseEnvelope(bytes: ByteArray, expectedLabel: String? = null): Pair<String, ByteArray>? {
        if (bytes.size < 6) return null
        val labelLength = bytes[0].toInt() and 0xff
        if (labelLength == 0 || bytes.size < 6 + labelLength || bytes[1 + labelLength] != 0x1e.toByte()) return null
        val length = MiPlayFrame.readInt(bytes, 2 + labelLength)
        if (length < 0 || bytes.size != 6 + labelLength + length) return null
        val label = String(bytes, 1, labelLength, Charsets.US_ASCII)
        if (expectedLabel != null && label != expectedLabel) return null
        return label to bytes.copyOfRange(6 + labelLength, bytes.size)
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray = hmac("HmacSHA256", key, data)

    fun keyVariants(authKey: String): List<ByteArray> = listOf(
        authKey.toByteArray(Charsets.US_ASCII),
        authKey.substring(0, 16).toByteArray(Charsets.US_ASCII),
        authKey.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    )

    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun hmac(algorithm: String, key: ByteArray, data: ByteArray) = Mac.getInstance(algorithm).run {
        init(SecretKeySpec(key, algorithm))
        doFinal(data)
    }

    private fun aes(mode: Int, key: ByteArray, iv: ByteArray, input: ByteArray) =
        Cipher.getInstance("AES/CBC/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(input)
        }

    private fun crc32Mpeg2(bytes: ByteArray): Int {
        var crc = -1
        for (byte in bytes) {
            crc = crc xor ((byte.toInt() and 0xff) shl 24)
            repeat(8) { crc = if (crc < 0) (crc shl 1) xor 0x04c11db7 else crc shl 1 }
        }
        return crc
    }
}
