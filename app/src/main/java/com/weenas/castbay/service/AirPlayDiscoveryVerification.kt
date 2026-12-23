package com.weenas.castbay.service

import java.util.Locale

/** Pure matching rules for verifying that NSD exposed the exact AirPlay service we registered. */
internal object AirPlayDiscoveryVerification {
    fun hasMatchingCandidates(expectedTypes: Set<String>, matchingTypes: Set<String>): Boolean =
        expectedTypes.isNotEmpty() && expectedTypes.all(matchingTypes::contains)

    fun matchesCandidate(
        expectedName: String,
        expectedType: String,
        actualName: String,
        actualType: String
    ): Boolean = expectedName.equals(actualName, ignoreCase = true) && sameType(expectedType, actualType)

    fun matchesResolved(
        expectedName: String,
        expectedType: String,
        expectedPort: Int,
        actualName: String,
        actualType: String,
        actualPort: Int
    ): Boolean = matchesCandidate(expectedName, expectedType, actualName, actualType) && actualPort == expectedPort

    private fun sameType(first: String, second: String): Boolean =
        first.trimEnd('.').lowercase(Locale.ROOT) == second.trimEnd('.').lowercase(Locale.ROOT)
}
