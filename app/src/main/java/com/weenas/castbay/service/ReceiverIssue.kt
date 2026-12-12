package com.weenas.castbay.service

import com.weenas.castbay.R

/** Safe, localized explanations for receiver errors and connection endings. */
data class ReceiverIssue(
    val kind: Kind,
    val automaticRetries: Int = 0,
    val retriesExhausted: Boolean = false
) {
    enum class Kind { UNKNOWN, DISCOVERY_START, STARTUP_TIMEOUT, REMOTE_DISCONNECTED, NETWORK_INTERRUPTED }
}

/** Maps failures to screen copy; raw details stay in diagnostics. */
object ReceiverIssueMessages {
    data class Message(val resourceId: Int, val retryCount: Int? = null)

    fun forScreen(issue: ReceiverIssue?): Message {
        if (issue == null) return Message(R.string.error_receiver_unknown)
        if (issue.retriesExhausted) return Message(R.string.error_retry_exhausted, issue.automaticRetries)
        val resource = when (issue.kind) {
            ReceiverIssue.Kind.UNKNOWN -> R.string.error_receiver_unknown
            ReceiverIssue.Kind.DISCOVERY_START -> R.string.error_discovery_action
            ReceiverIssue.Kind.STARTUP_TIMEOUT -> R.string.error_startup_timeout_action
            ReceiverIssue.Kind.REMOTE_DISCONNECTED -> R.string.disconnect_remote_action
            ReceiverIssue.Kind.NETWORK_INTERRUPTED -> R.string.disconnect_network_action
        }
        return Message(resource)
    }
}
