package com.weenas.castbay.service

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import com.weenas.castbay.util.Diagnostics
import com.weenas.castbay.util.Log
import java.io.IOException
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.Locale

/**
 * TXT key/value pairs for `_airplay._tcp` and `_raop._tcp`.
 * They must be identical to what the protocol core returns from /info and uses
 * in its handshake, so they normally come from [NativeBridge.discoveryRecords].
 */
data class DiscoveryRecords(
    val airplay: Map<String, String>,
    val raop: Map<String, String>
) {
    companion object {
        /** Mirror of RPiPlay's lib/dnssdint.h, used only when the native library is missing. */
        val FALLBACK = DiscoveryRecords(
            airplay = linkedMapOf(
                "features" to "0x5A7FFEE6",
                "flags" to "0x4",
                "model" to "AppleTV2,1",
                "pk" to "b07727d6f6cd6e08b58ede525ec3cdeaa252ad9f683feb212ef8a205246554e7",
                "pi" to "2e388006-13ba-4041-9a67-25dd4a43d536",
                "srcvers" to "220.68",
                "vv" to "2"
            ),
            raop = linkedMapOf(
                "ch" to "2",
                "cn" to "0,1,2,3",
                "da" to "true",
                "et" to "0,3,5",
                "vv" to "2",
                "ft" to "0x5A7FFEE6",
                "am" to "AppleTV2,1",
                "md" to "0,1,2",
                "rhd" to "5.6.0.0",
                "pw" to "false",
                "sr" to "44100",
                "ss" to "16",
                "sv" to "false",
                "tp" to "UDP",
                "txtvers" to "1",
                "sf" to "0x4",
                "vs" to "220.68",
                "vn" to "65537",
                "pk" to "b07727d6f6cd6e08b58ede525ec3cdeaa252ad9f683feb212ef8a205246554e7"
            )
        )
    }
}

/** Where one DNS-SD service's registration with Android's NsdManager stands. */
sealed interface Registration {
    /** Not asked for since the app started, or withdrawn when the receiver stopped. */
    data object Off : Registration
    data object Pending : Registration
    /** NsdManager accepted registration; the record is still being checked on the network. */
    data class Verifying(val port: Int) : Registration
    data class Registered(val port: Int) : Registration
    /** [errorCode] is NsdManager's; null when registering threw instead of calling back. */
    data class Failed(val errorCode: Int?) : Registration
}

/** A registration that failed, kept after the advertiser stops so Diagnostics can show it. */
data class DiscoveryFailure(val serviceType: String, val errorCode: Int?, val atMs: Long)

/** What the network check reads: each service's registration and the latest failure. */
data class DiscoveryStatus(
    val airplay: Registration = Registration.Off,
    val raop: Registration = Registration.Off,
    val lastFailure: DiscoveryFailure? = null
)

/** Publishes AirPlay and RAOP DNS-SD records for the active protocol listener. */
class AirPlayDiscoveryAdvertiser(context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val preferences = appContext.getSharedPreferences("airplay_identity", Context.MODE_PRIVATE)

    private var socket: ServerSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val registrations = mutableListOf<NsdManager.RegistrationListener>()
    private val discoveryListeners = mutableMapOf<String, NsdManager.DiscoveryListener>()
    private val registeredTypes = mutableSetOf<String>()
    private val registeredNames = mutableMapOf<String, String>()
    private val verifiedTypes = mutableSetOf<String>()
    private val candidateTypes = mutableSetOf<String>()
    private val resolvingTypes = mutableSetOf<String>()
    private val registrationGeneration = CallbackGeneration()
    private val healthPolicy = AirPlayDiscoveryHealthPolicy()
    private var running = false
    private var retries = 0
    private var readyNotified = false
    private var verificationStartedAtMs = 0L
    private var verificationGeneration = 0L
    private var backgroundHealthCheck = false
    /** NsdManager did not register or expose the services, so [responder] announces them. */
    private var ownActive = false
    private val responder = MdnsResponder(appContext)
    private var announced: Triple<String, Int, DiscoveryRecords>? = null
    private var registerAll: (() -> Unit)? = null
    /** NsdManager sometimes never answers when the same names were withdrawn a moment ago: try again. */
    private val watchdog: Runnable = Runnable {
        if (!running || registeredTypes.size == 2) return@Runnable
        if (DiscoveryRecovery.after(null, retries) == DiscoveryRecovery.Step.ANNOUNCE_BY_ITSELF) {
            Diagnostics.record("discovery", "Registering did not finish after $retries retries")
            if (!startOwnResponder("NsdManager did not answer")) failDiscovery(AIRPLAY, null, "NsdManager did not answer")
            return@Runnable
        }
        retries++
        Diagnostics.record("discovery", "Registering is slow, trying again ($retries)")
        unregisterAll()
        registerAll?.invoke()
        mainHandler.postDelayed(watchdog, REGISTER_TIMEOUT_MS)
    }
    private val verificationWatchdog = Runnable {
        if (!running || ownActive || verifiedTypes.size == 2) return@Runnable
        val missing = listOf(AIRPLAY, RAOP).filterNot(verifiedTypes::contains)
        val elapsed = (System.currentTimeMillis() - verificationStartedAtMs).coerceAtLeast(0)
        if (backgroundHealthCheck) {
            handleBackgroundHealthFailure(verificationGeneration, "mDNS health check timed out after ${elapsed}ms; missing ${missing.joinToString()}")
            return@Runnable
        }
        if (AirPlayDiscoveryVerification.hasMatchingCandidates(setOf(AIRPLAY, RAOP), candidateTypes)) {
            finishSelfCheck(verificationGeneration, resolved = false)
            return@Runnable
        }
        record("mDNS self-check timed out after ${elapsed}ms; not verified: ${missing.joinToString()}")
        if (!startOwnResponder("mDNS self-check timed out for ${missing.joinToString()}")) {
            failDiscovery(missing.firstOrNull() ?: AIRPLAY, null, "self-check timed out and built-in responder could not start")
        }
    }
    private var onReady: (() -> Unit)? = null
    private var onError: ((String) -> Unit)? = null

    @Volatile private var _status = DiscoveryStatus()
    /** Read from any thread; updated on the main thread as NsdManager calls back. */
    val status: DiscoveryStatus get() = _status

    /** Uses [protocolPort] when native AirPlay is active, otherwise opens a discovery-only probe. */
    fun start(
        name: String,
        protocolPort: Int? = null,
        records: DiscoveryRecords = DiscoveryRecords.FALLBACK,
        onReady: () -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        if (running) return true
        this.onReady = onReady
        this.onError = onError
        val displayName = DeviceName.fitForMdnsLabel(
            name.trim().ifBlank { "CastBay" },
            prefixBytes = 13
        )
        _status = _status.copy(airplay = Registration.Pending, raop = Registration.Pending)
        var registering: String? = null
        return try {
            val listenerSocket = protocolPort?.let { null } ?: ServerSocket(0)
            socket = listenerSocket
            running = true
            listenerSocket?.let {
                Thread({ acceptAndCloseConnections(it) }, "AirPlay-discovery-probe").apply {
                    isDaemon = true
                    start()
                }
            }
            val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifiManager.createMulticastLock("CastBay-mDNS").apply {
                setReferenceCounted(false)
                acquire()
            }
            record("AirPlay discovery multicast lock acquired (held=${multicastLock?.isHeld == true})")
            runCatching {
                val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wifiManager.createWifiLock(mode, "CastBay-WiFi").apply {
                    setReferenceCounted(false)
                    acquire()
                }
                record("AirPlay discovery Wi-Fi lock acquired (held=${wifiLock?.isHeld == true})")
            }.onFailure { Log.w(TAG, "Could not acquire Wi-Fi lock", it) }

            val deviceId = deviceId()
            val advertisedPort = protocolPort ?: requireNotNull(listenerSocket).localPort
            announced = Triple(displayName, advertisedPort, records)
            ownActive = false
            readyNotified = false
            backgroundHealthCheck = false
            healthPolicy.reset()
            verifiedTypes.clear()
            resolvingTypes.clear()
            registeredNames.clear()
            discoveryListeners.clear()
            // Same layout as RPiPlay's dnssd_register_airplay / dnssd_register_raop.
            registerAll = {
                val generation = registrationGeneration.next()
                register(generation, AIRPLAY, displayName, advertisedPort,
                    linkedMapOf("deviceid" to deviceId) + records.airplay)
                registering = RAOP
                register(generation, RAOP, "${deviceId.replace(":", "")}@$displayName", advertisedPort,
                    records.raop)
            }
            registering = AIRPLAY
            retries = 0
            mainHandler.removeCallbacks(watchdog)
            if (com.weenas.castbay.BuildConfig.DEBUG && preferences.getBoolean("force_own_mdns", false)) {
                // For testing the fallback without a box whose NsdManager is broken.
                mainHandler.post { startOwnResponder("forced for testing") }
            } else {
                registerAll?.invoke()
                mainHandler.postDelayed(watchdog, REGISTER_TIMEOUT_MS)
            }
            true
        } catch (error: Exception) {
            Log.e(TAG, "Could not advertise AirPlay discovery", error)
            stop()
            // Failing before either service was registered (the socket, the multicast lock)
            // leaves AirPlay unadvertised, so it is put down to that.
            noteFailure(registering ?: AIRPLAY, null)
            false
        }
    }

    /** Announces the services without NsdManager. Main thread. True when it is announcing. */
    private fun startOwnResponder(reason: String): Boolean {
        if (ownActive) return true
        val (name, port, records) = announced ?: return false
        val id = deviceId()
        val airplayName = registeredNames[AIRPLAY] ?: name
        val raopName = registeredNames[RAOP] ?: "${id.replace(":", "")}@$airplayName"
        mainHandler.removeCallbacks(watchdog)
        mainHandler.removeCallbacks(verificationWatchdog)
        stopSelfDiscovery()
        unregisterAll()
        val services = listOf(
            MdnsService(AIRPLAY, airplayName, port, linkedMapOf("deviceid" to id) + records.airplay),
            MdnsService(RAOP, raopName, port, records.raop)
        )
        val host = "castbay-" + id.replace(":", "").takeLast(6).lowercase()
        if (!responder.start(host, services)) return false
        ownActive = true
        Diagnostics.record("discovery", "Announcing by itself because: $reason")
        Log.i(TAG, "Announcing by itself because: $reason")
        update(AIRPLAY, Registration.Registered(port))
        update(RAOP, Registration.Registered(port))
        registeredTypes.addAll(listOf(AIRPLAY, RAOP))
        if (!readyNotified) {
            readyNotified = true
            onReady?.invoke()
        }
        return true
    }

    private fun unregisterAll() {
        // NsdManager may deliver callbacks after unregistering or retrying; reject that generation.
        registrationGeneration.next()
        registrations.forEach { listener ->
            try {
                nsdManager.unregisterService(listener)
            } catch (error: IllegalArgumentException) {
                Log.d(TAG, "mDNS registration was not active", error)
            }
        }
        registrations.clear()
        registeredTypes.clear()
        registeredNames.clear()
    }

    fun stop() {
        running = false
        mainHandler.removeCallbacks(watchdog)
        mainHandler.removeCallbacks(verificationWatchdog)
        stopSelfDiscovery()
        responder.stop()
        ownActive = false
        registerAll = null
        unregisterAll()
        // A failure stays visible; anything else is no longer advertised.
        _status = _status.copy(airplay = withdrawn(_status.airplay), raop = withdrawn(_status.raop))
        multicastLock?.let {
            val wasHeld = it.isHeld
            if (wasHeld) it.release()
            record("AirPlay discovery multicast lock released (wasHeld=$wasHeld, held=${it.isHeld})")
        }
        multicastLock = null
        wifiLock?.let {
            val wasHeld = it.isHeld
            if (wasHeld) it.release()
            record("AirPlay discovery Wi-Fi lock released (wasHeld=$wasHeld, held=${it.isHeld})")
        }
        wifiLock = null
        backgroundHealthCheck = false
        healthPolicy.reset()
        socket?.close()
        socket = null
        onReady = null
        onError = null
        verifiedTypes.clear()
        candidateTypes.clear()
        resolvingTypes.clear()
        readyNotified = false
    }

    private fun register(generation: Long, type: String, name: String, port: Int, attributes: Map<String, String>) {
        val info = NsdServiceInfo().apply {
            serviceName = name
            serviceType = type
            this.port = port
            attributes.forEach { (key, value) -> setAttribute(key, value) }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                mainHandler.post {
                    if (!running || ownActive || !registrationGeneration.isCurrent(generation)) return@post
                    record("NsdManager registration callback succeeded for $type as ${serviceInfo.serviceName} on port $port")
                    registeredTypes.add(type)
                    registeredNames[type] = serviceInfo.serviceName
                    update(type, Registration.Verifying(port))
                    if (registeredTypes.size == 2 && !readyNotified) {
                        readyNotified = true
                        mainHandler.removeCallbacks(watchdog)
                        record("Both NSD registration callbacks succeeded; starting asynchronous mDNS self-check")
                        // Receiver startup must not wait for multicast discovery callbacks.
                        onReady?.invoke()
                        startSelfDiscovery(generation)
                    }
                }
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                mainHandler.post {
                    val current = registrationGeneration.isCurrent(generation)
                    record("NsdManager registration callback failed for $type (code=$errorCode, running=$running, current=$current)")
                    if (!running || ownActive || !current) return@post
                    // An internal error or an old registration still active is often gone a moment
                    // later (seen on a TV box with an old Android, code 0): try again first.
                    if (DiscoveryRecovery.after(errorCode, retries) == DiscoveryRecovery.Step.RETRY) {
                        mainHandler.removeCallbacks(watchdog)
                        mainHandler.postDelayed(watchdog, RETRY_DELAY_MS)
                        record("Registering $type failed (NsdManager code $errorCode), will try again")
                        return@post
                    }
                    // The system will not do it: announce by ourselves, and only if that fails too give up.
                    if (startOwnResponder("NsdManager failed ($type, code $errorCode)")) return@post
                    failDiscovery(type, errorCode, "NsdManager registration failed")
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                mainHandler.post {
                    val current = registrationGeneration.isCurrent(generation)
                    record("NsdManager unregistration callback for $type (running=$running, current=$current)")
                }
            }
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                mainHandler.post {
                    val current = registrationGeneration.isCurrent(generation)
                    val message = "NsdManager unregistration callback failed for $type (code=$errorCode, running=$running, current=$current)"
                    Log.w(TAG, message)
                    Diagnostics.record("discovery", message)
                }
            }
        }
        registrations.add(listener)
        if (com.weenas.castbay.BuildConfig.DEBUG &&
            preferences.getBoolean("simulate_nsd_false_success", false)
        ) {
            // Diagnostic mode: mimic Android calling onServiceRegistered while deliberately
            // skipping registerService(). This reproduces an NSD false-success condition so
            // the asynchronous self-check can prove that the built-in responder is visible.
            record("TEST: simulating false NSD success for $type; no system record is registered")
            listener.onServiceRegistered(info)
        } else {
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    /**
     * Runs a lightweight mDNS browse+resolve health check while the receiver is idle/waiting in
     * the background (triggered by [com.weenas.castbay.receiver.WakeJobService]). Healthy devices
     * see zero disruption; failures trigger NSD re-registration first and fall back to the
     * built-in [MdnsResponder] on consecutive failures.
     */
    fun checkHealth() {
        mainHandler.post {
            if (!running) return@post
            if (ownActive) {
                record("Background discovery health check: built-in mDNS responder active")
                return@post
            }
            if (discoveryListeners.isNotEmpty()) {
                record("Background discovery health check skipped: check already in progress")
                return@post
            }
            val generation = registrationGeneration.current()
            if (registeredTypes.size < 2) {
                handleBackgroundHealthFailure(generation, "NSD registrations incomplete (${registeredTypes.size}/2)")
                return@post
            }
            record("Background discovery health check started")
            startSelfDiscovery(generation, isBackgroundHealthCheck = true)
        }
    }

    private fun handleBackgroundHealthFailure(generation: Long, reason: String) {
        if (!running || ownActive || !registrationGeneration.isCurrent(generation)) return
        mainHandler.removeCallbacks(verificationWatchdog)
        stopSelfDiscovery()
        backgroundHealthCheck = false
        when (healthPolicy.onFailed()) {
            AirPlayDiscoveryHealthPolicy.Action.NONE -> Unit
            AirPlayDiscoveryHealthPolicy.Action.REREGISTER_NSD -> {
                record("Background discovery health check failed ($reason); re-registering NSD (attempt ${healthPolicy.consecutiveFailures})")
                retries = 0
                readyNotified = true // Receiver is already running; avoid re-invoking onReady.
                unregisterAll()
                registerAll?.invoke()
                mainHandler.postDelayed(watchdog, REGISTER_TIMEOUT_MS)
            }
            AirPlayDiscoveryHealthPolicy.Action.FALLBACK_OWN_RESPONDER -> {
                record("Background discovery health check failed consecutively (${healthPolicy.consecutiveFailures}x: $reason); switching to built-in mDNS responder")
                if (!startOwnResponder("background health check failed consecutively ($reason)")) {
                    failDiscovery(AIRPLAY, null, "background health check failed and built-in responder could not start")
                }
            }
        }
    }

    /** Verifies both DNS-SD records after registration without blocking receiver startup. */
    private fun startSelfDiscovery(generation: Long, isBackgroundHealthCheck: Boolean = false) {
        if (!running || ownActive || !registrationGeneration.isCurrent(generation)) return
        backgroundHealthCheck = isBackgroundHealthCheck
        verifiedTypes.clear()
        candidateTypes.clear()
        resolvingTypes.clear()
        verificationStartedAtMs = System.currentTimeMillis()
        verificationGeneration = generation
        mainHandler.removeCallbacks(verificationWatchdog)
        mainHandler.postDelayed(verificationWatchdog, SELF_DISCOVERY_TIMEOUT_MS)

        listOf(AIRPLAY, RAOP).forEach { type ->
            if (ownActive || !running || !registrationGeneration.isCurrent(generation)) return
            val expectedName = registeredNames[type] ?: run {
                record("mDNS self-check cannot start for $type: registration name is missing")
                if (!startOwnResponder("registration name missing for $type")) {
                    failDiscovery(type, null, "registration name missing")
                }
                return
            }
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) {
                    onMain(generation) { record("mDNS self-check started for $type") }
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    onMain(generation) {
                        if (ownActive || type in verifiedTypes || type in resolvingTypes) return@onMain
                        if (!AirPlayDiscoveryVerification.matchesCandidate(
                                expectedName, type, serviceInfo.serviceName, serviceInfo.serviceType
                            )
                        ) return@onMain
                        candidateTypes.add(type)
                        resolvingTypes.add(type)
                        record("mDNS self-check found matching $type browse candidate; resolving")
                        try {
                            nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                                override fun onServiceResolved(resolved: NsdServiceInfo) {
                                    onMain(generation) {
                                        resolvingTypes.remove(type)
                                        if (ownActive || type in verifiedTypes) return@onMain
                                        val expectedPort = announced?.second ?: return@onMain
                                        if (AirPlayDiscoveryVerification.matchesResolved(
                                                expectedName,
                                                type,
                                                expectedPort,
                                                resolved.serviceName,
                                                resolved.serviceType,
                                                resolved.port
                                            )
                                        ) {
                                            verifiedTypes.add(type)
                                            record("mDNS self-check passed for $type on port ${resolved.port}")
                                            if (verifiedTypes.size == 2) finishSelfCheck(generation)
                                        } else {
                                            record("mDNS self-check resolved a non-matching $type service")
                                        }
                                    }
                                }

                                override fun onResolveFailed(failed: NsdServiceInfo, errorCode: Int) {
                                    onMain(generation) {
                                        resolvingTypes.remove(type)
                                        record("mDNS self-check resolve failed for $type (code $errorCode)")
                                    }
                                }
                            })
                        } catch (error: Exception) {
                            resolvingTypes.remove(type)
                            record("mDNS self-check resolve threw for $type (${error.javaClass.simpleName})")
                        }
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                override fun onDiscoveryStopped(serviceType: String) {
                    onMain(generation) { record("mDNS self-check stopped for $type") }
                }
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    onMain(generation) {
                        record("mDNS self-check could not start for $type (code $errorCode)")
                        if (backgroundHealthCheck) {
                            handleBackgroundHealthFailure(generation, "self-check could not start for $type (code $errorCode)")
                        } else if (!startOwnResponder("self-check could not start for $type (code $errorCode)")) {
                            failDiscovery(type, errorCode, "self-check could not start")
                        }
                    }
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    onMain(generation) { record("mDNS self-check could not stop for $type (code $errorCode)") }
                }
            }
            discoveryListeners[type] = listener
            try {
                nsdManager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
                record("Requested mDNS self-check for $type")
            } catch (error: Exception) {
                record("mDNS self-check threw for $type (${error.javaClass.simpleName})")
                if (!startOwnResponder("self-check threw for $type (${error.javaClass.simpleName})")) {
                    failDiscovery(type, null, "self-check threw ${error.javaClass.simpleName}")
                }
            }
        }
    }

    private fun finishSelfCheck(generation: Long, resolved: Boolean = true) {
        if (!running || ownActive || !registrationGeneration.isCurrent(generation)) return
        mainHandler.removeCallbacks(verificationWatchdog)
        val wasBackground = backgroundHealthCheck
        backgroundHealthCheck = false
        val port = announced?.second ?: return
        update(AIRPLAY, Registration.Registered(port))
        update(RAOP, Registration.Registered(port))
        val elapsed = (System.currentTimeMillis() - verificationStartedAtMs).coerceAtLeast(0)
        if (resolved) {
            healthPolicy.onPassed()
            record(
                if (wasBackground) "Background discovery health check passed in ${elapsed}ms"
                else "AirPlay and RAOP mDNS self-check passed in ${elapsed}ms"
            )
        } else {
            record("Matching AirPlay and RAOP browse candidates were visible; keeping NSD registrations after resolve did not complete in ${elapsed}ms")
        }
        stopSelfDiscovery()
    }

    private fun stopSelfDiscovery() {
        discoveryListeners.values.forEach { listener ->
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (error: Exception) {
                Log.d(TAG, "mDNS self-check was not active", error)
            }
        }
        discoveryListeners.clear()
        resolvingTypes.clear()
    }

    private fun failDiscovery(type: String, errorCode: Int?, detail: String) {
        val callback = onError
        stop()
        noteFailure(type, errorCode)
        callback?.invoke("Local network discovery failed ($type): $detail")
    }

    private fun onMain(generation: Long, action: () -> Unit) {
        mainHandler.post {
            if (running && registrationGeneration.isCurrent(generation)) action()
        }
    }

    private fun record(message: String) {
        Log.i(TAG, message)
        Diagnostics.record("discovery", message)
    }

    private fun update(type: String, registration: Registration) {
        _status = if (type == AIRPLAY) _status.copy(airplay = registration) else _status.copy(raop = registration)
    }

    private fun withdrawn(registration: Registration) =
        if (registration is Registration.Failed) registration else Registration.Off

    private fun noteFailure(type: String, errorCode: Int?) {
        update(type, Registration.Failed(errorCode))
        _status = _status.copy(lastFailure = DiscoveryFailure(type, errorCode, System.currentTimeMillis()))
        Diagnostics.record("discovery", "Registering $type failed" + (errorCode?.let { " (NsdManager code $it)" } ?: ""))
    }

    private fun acceptAndCloseConnections(listenerSocket: ServerSocket) {
        while (!listenerSocket.isClosed) {
            try {
                listenerSocket.accept().close()
            } catch (_: IOException) {
                break
            }
        }
    }

    private fun deviceId(): String {
        preferences.getString("device_id", null)?.let { return it }
        val bytes = ByteArray(6).also(SecureRandom()::nextBytes)
        bytes[0] = ((bytes[0].toInt() and 0xFE) or 0x02).toByte()
        val id = bytes.joinToString(":") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
        preferences.edit().putString("device_id", id).apply()
        return id
    }

    fun hardwareAddress(): ByteArray = deviceId().split(":")
        .map { it.toInt(16).toByte() }
        .toByteArray()

    companion object {
        private const val TAG = "AirPlayDiscovery"
        const val AIRPLAY = "_airplay._tcp"
        const val RAOP = "_raop._tcp"
        private const val REGISTER_TIMEOUT_MS = 8_000L
        private const val SELF_DISCOVERY_TIMEOUT_MS = 5_000L
        private const val RETRY_DELAY_MS = 1_500L
    }
}
