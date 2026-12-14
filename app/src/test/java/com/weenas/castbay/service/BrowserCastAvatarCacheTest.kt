package com.weenas.castbay.service

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCastAvatarCacheTest {
    private val url = "https://id.weenas.com/avatars/user?v=1"

    @Test
    fun memoryAndDiskHitsDoNotDownloadAgain() = withCacheDirectory { directory ->
        var downloads = 0
        val expected = byteArrayOf(1, 2, 3)
        val first = BrowserCastAvatarCache(directory, { 1_000L }) { downloads++; expected }

        assertArrayEquals(expected, first.get(url))
        assertArrayEquals(expected, first.get(url)) // In-memory hit.
        assertEquals(1, downloads)

        val afterProcessRestart = BrowserCastAvatarCache(directory, { 2_000L }) { downloads++; null }
        assertArrayEquals(expected, afterProcessRestart.get(url)) // Disk hit.
        assertEquals(1, downloads)
    }

    @Test
    fun expiredMemoryAndDiskEntriesAreDownloadedAgain() = withCacheDirectory { directory ->
        var now = 10_000L
        var downloads = 0
        val cache = BrowserCastAvatarCache(directory, { now }) { downloads++; byteArrayOf(downloads.toByte()) }

        assertArrayEquals(byteArrayOf(1), cache.get(url))
        now += BrowserCastAvatarCache.MAX_AGE_MS
        assertArrayEquals(byteArrayOf(2), cache.get(url))
        assertEquals(2, downloads)
    }

    @Test
    fun rejectsUrlsOutsideTheIdentityAvatarAllowlistWithoutNetworkAccess() = withCacheDirectory { directory ->
        var downloads = 0
        val cache = BrowserCastAvatarCache(directory, { 1L }) { downloads++; byteArrayOf(1) }

        assertNull(cache.get("https://example.com/avatars/user"))
        assertNull(cache.get("http://id.weenas.com/avatars/user"))
        assertEquals(0, downloads)
    }

    @Test
    fun memoryAndDiskBudgetsStayWithinTwentyMegabytes() = withCacheDirectory { directory ->
        val payload = ByteArray(BrowserCastAvatarCache.MAX_AVATAR_BYTES) { 1 }
        val cache = BrowserCastAvatarCache(directory, { 1_000L }) { payload }
        repeat(40) { index -> cache.get("https://id.weenas.com/avatars/$index") }

        val diskBytes = directory.listFiles().orEmpty().sumOf(File::length)
        assertTrue(diskBytes <= BrowserCastAvatarCache.DISK_CACHE_BYTES)
        assertTrue(BrowserCastAvatarCache.MEMORY_CACHE_BYTES + diskBytes <= BrowserCastAvatarCache.TOTAL_CACHE_BYTES)
    }

    private fun withCacheDirectory(test: (File) -> Unit) {
        val directory = Files.createTempDirectory("browser-cast-avatar-cache").toFile()
        try {
            test(directory)
        } finally {
            directory.deleteRecursively()
        }
    }
}
