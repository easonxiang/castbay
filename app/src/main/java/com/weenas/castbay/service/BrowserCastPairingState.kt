package com.weenas.castbay.service

/** The code and QR become usable together, only after the signaling socket is open. */
sealed interface BrowserCastPairingState {
    data object Empty : BrowserCastPairingState
    data class Ready(val code: String) : BrowserCastPairingState
    data class Refreshing(val lastCode: String?) : BrowserCastPairingState
    data class Failed(val lastCode: String?) : BrowserCastPairingState

    val displayedCode: String?
        get() = when (this) {
            Empty -> null
            is Ready -> code
            is Refreshing -> lastCode
            is Failed -> lastCode
        }
}

/** Serializes refresh generations so late HTTP/WebSocket callbacks cannot replace the current code. */
internal class BrowserCastPairingStateMachine {
    private var generation = 0L
    private var state: BrowserCastPairingState = BrowserCastPairingState.Empty

    @Synchronized
    fun beginRefresh(): Pair<Long, BrowserCastPairingState> {
        generation++
        val previousCode = state.displayedCode
        state = if (previousCode == null) BrowserCastPairingState.Empty else BrowserCastPairingState.Refreshing(previousCode)
        return generation to state
    }

    @Synchronized
    fun isCurrent(candidate: Long): Boolean = candidate == generation

    @Synchronized
    fun publish(candidate: Long, next: BrowserCastPairingState): Boolean {
        if (candidate != generation) return false
        state = next
        return true
    }

    @Synchronized
    fun stop() {
        generation++
        state = BrowserCastPairingState.Empty
    }
}
