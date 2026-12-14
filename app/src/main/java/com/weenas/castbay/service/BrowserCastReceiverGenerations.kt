package com.weenas.castbay.service

import java.util.concurrent.atomic.AtomicLong

/** Keeps unrelated signaling callback lifetimes from invalidating one another. */
internal class BrowserCastReceiverGenerations {
    private val peerRequests = AtomicLong()
    private val directSockets = AtomicLong()

    fun nextPeerRequest(): Long = peerRequests.incrementAndGet()
    fun isCurrentPeerRequest(generation: Long): Boolean = peerRequests.get() == generation

    fun nextDirectSocket(): Long = directSockets.incrementAndGet()
    fun isCurrentDirectSocket(generation: Long): Boolean = directSockets.get() == generation

    fun invalidatePeerRequests() {
        peerRequests.incrementAndGet()
    }

    fun invalidateDirectSockets() {
        directSockets.incrementAndGet()
    }
}
