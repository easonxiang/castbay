package com.weenas.castbay.service

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.LinkedHashMap

/** URL-keyed cache for the small, validated avatar images shown in browser-cast prompts. */
internal class BrowserCastAvatarCache(
    private val directory: File,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val download: (String) -> ByteArray? = ::downloadAvatar
) {
    private data class Entry(val savedAtMs: Long, val bytes: ByteArray)

    private val memory = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var memoryBytes = 0L

    @Synchronized
    fun get(url: String): ByteArray? {
        if (!BrowserCastReceiver.isValidAvatarUrl(url)) return null
        val now = nowMs()
        memory[url]?.let { entry ->
            if (now - entry.savedAtMs in 0 until MAX_AGE_MS) return entry.bytes
            removeMemory(url)
        }

        val file = fileFor(url)
        readDisk(file, now)?.let { entry ->
            remember(url, entry)
            return entry.bytes
        }

        val bytes = download(url)?.takeIf { it.isNotEmpty() && it.size <= MAX_AVATAR_BYTES } ?: return null
        val entry = Entry(now, bytes)
        remember(url, entry)
        writeDisk(file, entry)
        return bytes
    }

    private fun readDisk(file: File, now: Long): Entry? {
        if (!file.isFile || file.length() > MAX_AVATAR_BYTES + HEADER_BYTES) return null.also { file.delete() }
        return runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val savedAt = input.readLong()
                val length = file.length() - HEADER_BYTES
                if (length <= 0 || length > MAX_AVATAR_BYTES || now - savedAt !in 0 until MAX_AGE_MS) {
                    file.delete()
                    return null
                }
                val bytes = ByteArray(length.toInt())
                input.readFully(bytes)
                file.setLastModified(now)
                Entry(savedAt, bytes)
            }
        }.getOrElse {
            file.delete()
            null
        }
    }

    private fun writeDisk(file: File, entry: Entry) {
        if (entry.bytes.size + HEADER_BYTES > DISK_CACHE_BYTES || !directory.isDirectory && !directory.mkdirs()) return
        val temp = File(directory, "${file.name}.tmp")
        val written = runCatching {
            DataOutputStream(temp.outputStream().buffered()).use { out ->
                out.writeLong(entry.savedAtMs)
                out.write(entry.bytes)
            }
            if (!temp.renameTo(file)) throw java.io.IOException("avatar cache rename failed")
            true
        }.getOrDefault(false)
        if (!written) temp.delete()
        else trimDiskCache()
    }

    private fun remember(url: String, entry: Entry) {
        removeMemory(url)
        memory[url] = entry
        memoryBytes += entry.bytes.size
        val iterator = memory.entries.iterator()
        while (memoryBytes > MEMORY_CACHE_BYTES && iterator.hasNext()) {
            val eldest = iterator.next()
            memoryBytes -= eldest.value.bytes.size
            iterator.remove()
        }
    }

    private fun removeMemory(url: String) {
        memory.remove(url)?.let { memoryBytes -= it.bytes.size }
    }

    private fun trimDiskCache() {
        val files = directory.listFiles { file -> file.isFile && !file.name.endsWith(".tmp") }
            ?.sortedBy(File::lastModified) ?: return
        var total = files.sumOf(File::length)
        for (file in files) {
            if (total <= DISK_CACHE_BYTES) break
            total -= file.length()
            file.delete()
        }
    }

    private fun fileFor(url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        val name = digest.joinToString("") { "%02x".format(it) }
        return File(directory, "$name.avatar")
    }

    companion object {
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
        const val MAX_AVATAR_BYTES = 512 * 1024
        const val TOTAL_CACHE_BYTES = 20L * 1024 * 1024
        const val MEMORY_CACHE_BYTES = 2L * 1024 * 1024
        const val DISK_CACHE_BYTES = TOTAL_CACHE_BYTES - MEMORY_CACHE_BYTES
        private const val HEADER_BYTES = 8L

        private fun downloadAvatar(url: String): ByteArray? {
            val connection = (URL(url).openConnection() as? HttpURLConnection) ?: return null
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            connection.instanceFollowRedirects = false
            return try {
                if (connection.responseCode !in 200..299) return null
                val announcedSize = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                if (announcedSize > MAX_AVATAR_BYTES) return null
                connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream(minOf(announcedSize.coerceAtLeast(0L), MAX_AVATAR_BYTES.toLong()).toInt())
                    val buffer = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_AVATAR_BYTES) return null
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            } finally {
                connection.disconnect()
            }
        }

        fun forContext(context: Context): BrowserCastAvatarCache = BrowserCastAvatarCache(
            File(context.cacheDir, "browser-cast-avatars")
        )
    }
}

internal object BrowserCastAvatarCaches {
    @Volatile private var instance: BrowserCastAvatarCache? = null

    fun get(context: Context): BrowserCastAvatarCache = instance ?: synchronized(this) {
        instance ?: BrowserCastAvatarCache.forContext(context.applicationContext).also { instance = it }
    }
}
