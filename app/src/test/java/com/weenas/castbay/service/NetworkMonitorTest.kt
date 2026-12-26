package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class NetworkMonitorTest {
    @Test
    fun networkTransitionSummaryReportsChangesWithoutSensitiveValues() {
        val summary = networkTransitionSummary(
            NetworkStatus(NetworkStatus.Type.WIFI, "Private SSID", listOf("192.168.1.20")),
            NetworkStatus(NetworkStatus.Type.ETHERNET, null, listOf("10.0.0.12"))
        )

        val text = requireNotNull(summary)
        assertEquals(
            "Network changed: WIFI -> ETHERNET, addressesChanged=true, ssidAvailabilityChanged=true",
            text
        )
        assertFalse(text.contains("Private SSID"))
        assertFalse(text.contains("192.168.1.20"))
        assertFalse(text.contains("10.0.0.12"))
    }

    @Test
    fun networkTransitionSummaryOmitsUnchangedState() {
        val status = NetworkStatus(NetworkStatus.Type.WIFI, "Private SSID", listOf("192.168.1.20"))
        assertNull(networkTransitionSummary(status, status.copy()))
    }

    @Test
    fun ssidIsUnquotedAndWithheldValuesAreNull() {
        assertEquals("Home WiFi", NetworkMonitor.cleanSsid("\"Home WiFi\""))
        assertEquals("家里的网络", NetworkMonitor.cleanSsid("\"家里的网络\""))
        assertEquals("rawbytes", NetworkMonitor.cleanSsid("rawbytes"))
        assertNull(NetworkMonitor.cleanSsid("<unknown ssid>"))
        assertNull(NetworkMonitor.cleanSsid(""))
        assertNull(NetworkMonitor.cleanSsid(null))
        assertNull(NetworkMonitor.cleanSsid("\"\""))
    }

    @Test
    fun onlyReachableIpv4AddressesAreShown() {
        val addresses = listOf(
            "10.2.2.72", "127.0.0.1", "169.254.10.20", "fe80::1", "2408:8207::1", "10.2.2.72", "192.168.1.5"
        ).map(InetAddress::getByName)
        assertEquals(listOf("10.2.2.72", "192.168.1.5"), NetworkMonitor.ipv4Addresses(addresses))
    }

    @Test
    fun olderReadCannotPublishAfterANewerNetworkChange() {
        val revision = NetworkStatusRevision()
        val session = revision.beginSession()
        val slowRead = revision.ticket(session)!!
        val newNetwork = revision.changed(session)!!
        var published = ""

        assertFalse(revision.publishIfCurrent(slowRead) { published = "stale" })
        assertTrue(revision.publishIfCurrent(newNetwork) { published = "new network" })
        assertEquals("new network", published)
    }

    @Test
    fun callbacksFromAStoppedMonitorSessionAreIgnoredAfterRestart() {
        val revision = NetworkStatusRevision()
        val oldSession = revision.beginSession()
        revision.endSession()
        val newSession = revision.beginSession()

        assertFalse(revision.isSessionCurrent(oldSession))
        assertNull(revision.changed(oldSession))
        assertTrue(revision.isSessionCurrent(newSession))
    }
}
