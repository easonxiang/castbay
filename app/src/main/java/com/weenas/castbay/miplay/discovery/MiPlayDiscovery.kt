package com.weenas.castbay.miplay.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Base64
import com.weenas.castbay.util.Log
import java.security.MessageDigest
import java.util.UUID

/** Advertises the MiPlay receiver independently of AirPlay/RAOP DNS-SD records. */
internal class MiPlayDiscovery(context: Context) {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val prefs = app.getSharedPreferences("miplay_identity", Context.MODE_PRIVATE)
    private var listener: NsdManager.RegistrationListener? = null

    @Synchronized
    fun start(friendlyName: String, controlPort: Int): Boolean {
        if (listener != null) return true
        val uuid = deviceUuid()
        val suffix = sha256(uuid.toByteArray()).take(3).joinToString("") { "%02x".format(it) }
        val instance = sanitize("${friendlyName.take(42)}-$suffix").take(63)
        val txt = txtRecords(friendlyName, uuid, controlPort)
        val info = NsdServiceInfo().apply {
            serviceName = instance
            serviceType = SERVICE_TYPE
            port = DISCOVERY_PORT
            txt.forEach { (key, value) -> setAttribute(key, value.toByteArray(Charsets.UTF_8)) }
        }
        val registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                Log.i(TAG, "MiPlay discovery registered: ${serviceInfo.serviceName} on ${serviceInfo.port}")
            }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                synchronized(this@MiPlayDiscovery) { listener = null }
                Log.e(TAG, "MiPlay discovery registration failed: $errorCode")
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                Log.i(TAG, "MiPlay discovery withdrawn")
            }
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "MiPlay discovery withdrawal failed: $errorCode")
            }
        }
        return try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration)
            listener = registration
            true
        } catch (error: Exception) {
            Log.e(TAG, "Could not register MiPlay DNS-SD", error)
            false
        }
    }

    @Synchronized
    fun stop() {
        val active = listener ?: return
        listener = null
        runCatching { nsd.unregisterService(active) }
    }

    private fun deviceUuid(): String {
        prefs.getString("uuid", null)?.let { return it }
        val created = UUID.randomUUID().toString()
        prefs.edit().putString("uuid", created).commit()
        return created
    }

    private fun sanitize(value: String) = value.replace(Regex("[^A-Za-z0-9-]"), "-").trim('-').ifEmpty { "CastBay" }

    companion object {
        const val SERVICE_TYPE = "_mi-connect._udp."
        const val DISCOVERY_PORT = 56666
        const val CONTROL_PORT = 8899
        private const val TAG = "MiPlayDiscovery"

        /** Exposed for deterministic tests of the DNS-SD TXT binary fields. */
        internal fun txtRecords(name: String, uuid: String, controlPort: Int): LinkedHashMap<String, String> {
            val digest = MessageDigest.getInstance("SHA-256").digest(uuid.toByteArray(Charsets.UTF_8))
            val payload = java.io.ByteArrayOutputStream().apply {
                write(byteArrayOf(0x04, 0x83.toByte(), (controlPort ushr 8).toByte(), controlPort.toByte()))
                write(((digest[0].toInt() and 0xfc) or 0x02).toByte().toInt())
                write(digest, 1, 5)
                write(ByteArray(15))
                write("{\"mico\":{\"device_id\":\"$uuid\"}}".toByteArray(Charsets.UTF_8))
            }.toByteArray()
            val container = byteArrayOf(0x81.toByte(), 0x00, payload.size.toByte()) + payload
            return linkedMapOf(
                "name" to name.take(60),
                "version" to "65545",
                "apps" to "[5]",
                "appsData" to Base64.encodeToString(container, Base64.NO_WRAP),
                "dev" to "4",
                "sec" to "2",
                "flags" to "Ag==",
                "idHash" to Base64.encodeToString(digest.copyOfRange(0, 3), Base64.NO_WRAP),
                "commonData" to "0"
            )
        }

        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    }
}
