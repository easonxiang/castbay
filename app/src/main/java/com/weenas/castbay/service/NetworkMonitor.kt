package com.weenas.castbay.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.InetAddress

/** The TV's current network, as shown on the home screen. */
data class NetworkStatus(
    val type: Type = Type.NONE,
    /** Wi-Fi network name; null when not on Wi-Fi or when Android withholds it (see [NetworkMonitor]). */
    val ssid: String? = null,
    val ipv4: List<String> = emptyList()
) {
    enum class Type { WIFI, ETHERNET, OTHER, NONE }
}

/**
 * Follows the TV's local network: Ethernet, else Wi-Fi, never a VPN. The default network would
 * be a VPN when one is on (as on a Google TV with a VPN app), and its tunnel address isn't one a
 * phone on the same Wi-Fi can cast to. Android only reveals the Wi-Fi name (SSID) to apps
 * holding a location permission, with location services on; without it [NetworkStatus.ssid] is
 * null.
 */
class NetworkMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    private val wifi = appContext.getSystemService(WifiManager::class.java)

    private val _status = MutableStateFlow(NetworkStatus())
    val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    /** Every non-VPN network the device is on, with what is known of each. */
    private val lock = Any()
    private val networks = mutableMapOf<Network, Pair<NetworkCapabilities?, LinkProperties?>>()
    private val statusRevision = NetworkStatusRevision()
    private var session = 0L

    /**
     * NetworkCallback(int flags) only exists from API 31; calling it on older Android throws
     * NoSuchMethodError even with flags = 0, so the older constructor is picked separately.
     */
    private inner class Callback : ConnectivityManager.NetworkCallback {
        private val ownerSession: Long

        constructor(ownerSession: Long) : super() {
            this.ownerSession = ownerSession
        }

        @RequiresApi(Build.VERSION_CODES.S)
        constructor(flags: Int, ownerSession: Long) : super(flags) {
            this.ownerSession = ownerSession
        }

        // Before Android 8 only this comes for a network already up, without its
        // capabilities or addresses: they are asked for here.
        override fun onAvailable(network: Network) {
            if (!statusRevision.isSessionCurrent(ownerSession)) return
            val caps = connectivity.getNetworkCapabilities(network)
            val links = connectivity.getLinkProperties(network)
            updateNetwork(ownerSession, network) { current ->
                val (oldCaps, oldLinks) = current ?: (null to null)
                (oldCaps ?: caps) to (oldLinks ?: links)
            }
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            updateNetwork(ownerSession, network) { current -> caps to current?.second }
        }

        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            updateNetwork(ownerSession, network) { current -> current?.first to properties }
        }

        override fun onLost(network: Network) {
            updateNetwork(ownerSession, network) { null }
        }
    }

    private var registered = false
    private var callback: Callback? = null

    fun start() {
        synchronized(lock) {
            if (registered) return
            registered = true
            session = statusRevision.beginSession()
            networks.clear()
            _status.value = NetworkStatus()
            val nextCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // API 31+ redacts the SSID in callbacks unless location info is requested.
                Callback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO, session)
            } else {
                Callback(session)
            }
            callback = nextCallback
            // Keep registration serialized with stop(): otherwise stop could unregister this
            // callback before Android has finished registering it.
            val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
            try {
                connectivity.registerNetworkCallback(request, nextCallback)
            } catch (error: RuntimeException) {
                registered = false
                callback = null
                networks.clear()
                statusRevision.endSession()
                _status.value = NetworkStatus()
                throw error
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            if (!registered) return
            registered = false
            val oldCallback = callback
            callback = null
            networks.clear()
            statusRevision.endSession()
            _status.value = NetworkStatus()
            oldCallback?.let(connectivity::unregisterNetworkCallback)
        }
    }

    /** Re-reads the network, e.g. after the location permission was granted. */
    fun refresh() {
        val (ticket, snapshot) = synchronized(lock) {
            if (!registered) return
            val ticket = statusRevision.ticket(session) ?: return
            ticket to networks.toMap()
        }
        val refreshed = snapshot.mapNotNull { (network, current) ->
            val caps = connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
            network to (caps to (connectivity.getLinkProperties(network) ?: current.second))
        }.toMap()
        val nextTicket = synchronized(lock) {
            if (!registered || session != ticket.session || !statusRevision.isCurrent(ticket)) return
            networks.putAll(refreshed)
            statusRevision.changed(session) ?: return
        }
        publish(nextTicket)
    }

    fun canReadSsid(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun updateNetwork(
        ownerSession: Long,
        network: Network,
        update: (Pair<NetworkCapabilities?, LinkProperties?>?) -> Pair<NetworkCapabilities?, LinkProperties?>?
    ) {
        val ticket = synchronized(lock) {
            if (!registered || session != ownerSession) return
            val next = update(networks[network])
            if (next == null) networks.remove(network) else networks[network] = next
            statusRevision.changed(ownerSession) ?: return
        }
        publish(ticket)
    }

    private fun publish(ticket: NetworkStatusRevision.Ticket) {
        // The local network a phone casts over: Ethernet first, then Wi-Fi, then anything else.
        val (caps, links) = synchronized(lock) {
            if (!registered || !statusRevision.isCurrent(ticket)) return
            networks.values
                .filter { (c, _) -> c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
                .minByOrNull { (c, _) ->
                    when {
                        c!!.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
                        c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
                        else -> 2
                    }
                }
        } ?: (null to null)
        val type = when {
            caps == null -> NetworkStatus.Type.NONE
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkStatus.Type.ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkStatus.Type.WIFI
            else -> NetworkStatus.Type.OTHER
        }
        val nextStatus = NetworkStatus(
            type = type,
            ssid = if (type == NetworkStatus.Type.WIFI) readSsid(caps) else null,
            ipv4 = ipv4Addresses(links?.linkAddresses.orEmpty().map { it.address })
        )
        statusRevision.publishIfCurrent(ticket) {
            val previous = _status.value
            _status.value = nextStatus
            networkTransitionSummary(previous, nextStatus)?.let {
                com.weenas.castbay.util.Diagnostics.record("network", it)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun readSsid(caps: NetworkCapabilities?): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            cleanSsid((caps?.transportInfo as? WifiInfo)?.ssid)?.let { return it }
        }
        // Deprecated in API 31 but still the only way before it.
        return cleanSsid(wifi?.connectionInfo?.ssid)
    }

    companion object {
        /** Android quotes SSIDs and reports "<unknown ssid>" when it withholds them. */
        fun cleanSsid(raw: String?): String? {
            val value = raw?.trim() ?: return null
            if (value.isEmpty() || value == WifiManager.UNKNOWN_SSID || value == "0x") return null
            return value.removeSurrounding("\"").takeIf { it.isNotBlank() }
        }

        /** Usable IPv4 addresses: senders on the LAN reach the TV through these. */
        fun ipv4Addresses(addresses: List<InetAddress>): List<String> =
            addresses.filterIsInstance<Inet4Address>()
                .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress || it.isAnyLocalAddress }
                .mapNotNull { it.hostAddress }
                .distinct()
    }
}

/** Safe diagnostic summary: describes network changes without including addresses or SSIDs. */
internal fun networkTransitionSummary(previous: NetworkStatus, next: NetworkStatus): String? {
    if (previous == next) return null
    return "Network changed: ${previous.type} -> ${next.type}, " +
        "addressesChanged=${previous.ipv4 != next.ipv4}, " +
        "ssidAvailabilityChanged=${(previous.ssid != null) != (next.ssid != null)}"
}

/** Fences a slow status read from overwriting a newer network callback or monitor lifecycle. */
internal class NetworkStatusRevision {
    class Ticket internal constructor(val session: Long, val revision: Long)

    private var session = 0L
    private var revision = 0L

    @Synchronized
    fun beginSession(): Long {
        session++
        revision++
        return session
    }

    @Synchronized
    fun endSession() {
        session++
        revision++
    }

    @Synchronized
    fun isSessionCurrent(candidate: Long): Boolean = candidate == session

    @Synchronized
    fun ticket(candidate: Long): Ticket? = if (candidate == session) Ticket(session, revision) else null

    @Synchronized
    fun changed(candidate: Long): Ticket? {
        if (candidate != session) return null
        revision++
        return Ticket(session, revision)
    }

    @Synchronized
    fun isCurrent(ticket: Ticket): Boolean = ticket.session == session && ticket.revision == revision

    @Synchronized
    fun publishIfCurrent(ticket: Ticket, publish: () -> Unit): Boolean {
        if (!isCurrent(ticket)) return false
        publish()
        return true
    }
}
