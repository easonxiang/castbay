package com.weenas.castbay.service

/**
 * Decides how [AirPlayDiscoveryAdvertiser] reacts to a periodic background mDNS health check.
 *
 * Healthy devices see zero disruption ([Action.NONE]). A single failure triggers a clean NSD
 * re-registration, while consecutive failures fall back to the built-in [MdnsResponder] so
 * boxes whose system `mdnsd` stalls in the background stay discoverable.
 */
internal class AirPlayDiscoveryHealthPolicy {
    enum class Action {
        NONE,
        REREGISTER_NSD,
        FALLBACK_OWN_RESPONDER
    }

    var consecutiveFailures: Int = 0
        private set

    fun onPassed(): Action {
        consecutiveFailures = 0
        return Action.NONE
    }

    fun onFailed(): Action {
        consecutiveFailures++
        return if (consecutiveFailures == 1) {
            Action.REREGISTER_NSD
        } else {
            Action.FALLBACK_OWN_RESPONDER
        }
    }

    fun reset() {
        consecutiveFailures = 0
    }
}
