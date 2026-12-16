package com.weenas.castbay.service

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class BrowserFileSpaceTest {
    private lateinit var store: BrowserFileSpace
    private val alice = "A".repeat(43)
    private val bob = "B".repeat(43)

    @Before fun setUp() {
        store = BrowserFileSpace(RuntimeEnvironment.getApplication()) { 10L * 1024 * 1024 * 1024 }
        store.clear()
    }

    @After fun tearDown() { store.clear() }

    private fun save(owner: String): BrowserFileSpace.Entry {
        val reservation = store.reserve(owner, 4, byteArrayOf())
        reservation.file.writeBytes(byteArrayOf(1, 2, 3, 4))
        return store.commit(reservation, "photo.png", "image/png")
    }

    @Test fun entriesAreIsolatedForEveryOperation() {
        val entry = save(alice)
        assertEquals(1, store.list(alice).size)
        assertTrue(store.list(bob).isEmpty())
        assertNull(store.get(bob, entry.id))
        assertFalse(store.delete(bob, entry.id))
        assertFalse(store.setExpiry(bob, entry.id, System.currentTimeMillis() + 60_000))
        assertNull(store.get(alice, "../secret"))
        store.clear(bob)
        assertNotNull(store.get(alice, entry.id))
        assertTrue(store.delete(alice, entry.id))
        assertFalse(entry.file.exists())
    }

    @Test fun concurrentReservationsIncludeMetadataAndReleaseOnAbort() {
        val first = store.reserve(alice, 150L * 1024 * 1024, byteArrayOf())
        val error = runCatching { store.reserve(alice, 60L * 1024 * 1024, byteArrayOf()) }.exceptionOrNull()
        assertEquals("quota_exceeded", error?.message)
        store.abort(first)
        val second = store.reserve(alice, 60L * 1024 * 1024, byteArrayOf())
        store.abort(second)
        assertFalse(second.file.exists())
    }

    @Test fun incompleteFilesNeverEnterTheListAndExpiryRemovesStoredFiles() {
        val incomplete = store.reserve(alice, 8, byteArrayOf())
        assertTrue(runCatching { store.commit(incomplete, "x", "image/png") }.isFailure)
        store.abort(incomplete)
        assertTrue(store.list(alice).isEmpty())
        val entry = save(alice)
        assertFalse(store.setExpiry(alice, entry.id, 0))
        assertEquals(setOf(alice), store.cleanup(entry.expiry))
        assertTrue(store.cleanup(entry.expiry).isEmpty())
        assertNull(store.get(alice, entry.id))
        assertFalse(entry.file.exists())
    }

    @Test fun closingSpaceClearsAllOwnersAndPendingTransfers() {
        val a = save(alice)
        val b = save(bob)
        val pending = store.reserve(alice, 10, byteArrayOf())
        store.clear()
        assertFalse(a.file.exists())
        assertFalse(b.file.exists())
        assertFalse(pending.file.exists())
        assertTrue(store.owners().isEmpty())
    }
}
