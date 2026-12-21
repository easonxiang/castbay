package com.weenas.castbay.service

data class BrowserCastRequester(
    val displayName: String? = null,
    val avatarUrl: String? = null,
    val deadlineElapsedMs: Long = 0L,
    val pairwiseId: String? = null,
    val grantVersion: Int? = null
)

/**
 * Coordinates TV-side user confirmation for incoming browser-cast `peer-joined` requests:
 * enforces a 60-second auto-reject timeout, a short cooldown after rejections/timeouts to prevent
 * repeated prompt spam, and cleanup if the sender disconnects before the user responds.
 */
internal class BrowserCastApprovalGate(
    private val timeoutMs: Long = APPROVAL_TIMEOUT_MS,
    private val cooldownMs: Long = REJECT_COOLDOWN_MS,
    private val clockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val scheduleTimeout: (delayMs: Long, action: () -> Unit) -> () -> Unit,
    private val sendSignal: (type: String, alwaysAllow: Boolean) -> Unit,
    private val onPendingChanged: (BrowserCastRequester?) -> Unit,
    private val onRejected: () -> Unit
) {
    private val lock = Any()
    private var pending = false
    private var generation = 0L
    private var lastRejectedAtMs = 0L
    private var cancelTimeout: (() -> Unit)? = null

    fun isPending(): Boolean = synchronized(lock) { pending }

    fun onPeerJoined(canStart: Boolean, requester: BrowserCastRequester? = null, autoApprove: Boolean = false) {
        val pendingRequester = synchronized(lock) {
            if (pending) return
            if (!canStart) {
                sendSignal("reject", false)
                onRejected()
                return
            }
            if (autoApprove) {
                sendSignal("approve", false)
                return
            }
            val now = clockMs()
            if (lastRejectedAtMs > 0L && now - lastRejectedAtMs < cooldownMs) {
                sendSignal("reject", false)
                onRejected()
                return
            }
            pending = true
            val expectedGeneration = ++generation
            cancelTimeout = scheduleTimeout(timeoutMs) { onTimeout(expectedGeneration) }
            (requester ?: BrowserCastRequester()).copy(deadlineElapsedMs = now + timeoutMs)
        }
        onPendingChanged(pendingRequester)
    }

    fun answer(allow: Boolean, alwaysAllow: Boolean = false) {
        val cancel = synchronized(lock) {
            if (!pending) return
            pending = false
            generation++
            cancelTimeout.also { cancelTimeout = null }.also {
                if (!allow) lastRejectedAtMs = clockMs()
            }
        }
        cancel?.invoke()
        onPendingChanged(null)
        if (allow) {
            sendSignal("approve", alwaysAllow)
        } else {
            sendSignal("reject", false)
            onRejected()
        }
    }

    fun onPeerLeft() {
        val cancel = synchronized(lock) {
            if (!pending) return
            pending = false
            generation++
            cancelTimeout.also { cancelTimeout = null }
        }
        cancel?.invoke()
        onPendingChanged(null)
    }

    /** A deliberate trust revocation starts a fresh pairing flow, not the prior rejection cooldown. */
    fun onTrustRevoked() {
        synchronized(lock) {
            lastRejectedAtMs = 0L
        }
    }

    fun reset() {
        val (wasPending, cancel) = synchronized(lock) {
            val hadPending = pending
            pending = false
            generation++
            hadPending to cancelTimeout.also { cancelTimeout = null }
        }
        cancel?.invoke()
        if (wasPending) onPendingChanged(null)
    }

    private fun onTimeout(expectedGeneration: Long) {
        val timedOut = synchronized(lock) {
            if (!pending || generation != expectedGeneration) return
            pending = false
            generation++
            cancelTimeout = null
            lastRejectedAtMs = clockMs()
            true
        }
        if (timedOut) {
            onPendingChanged(null)
            sendSignal("reject", false)
            onRejected()
        }
    }

    companion object {
        const val APPROVAL_TIMEOUT_MS = 60_000L
        const val REJECT_COOLDOWN_MS = 15_000L
    }
}
