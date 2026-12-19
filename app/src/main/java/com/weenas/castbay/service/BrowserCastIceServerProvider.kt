package com.weenas.castbay.service

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection

internal class BrowserCastIceServerProvider(
    private val remoteCastBase: String,
    private val client: OkHttpClient,
    private val tokenProvider: () -> String?,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private var cachedServers: List<PeerConnection.IceServer>? = null
    private var cachedExpiresAtMs: Long = 0L

    fun getIceServers(): List<PeerConnection.IceServer> {
        val now = clockMs()
        synchronized(lock) {
            val cached = cachedServers
            if (cached != null && now < cachedExpiresAtMs) {
                return cached
            }
            cachedServers = null
            cachedExpiresAtMs = 0L
        }

        val fetched = fetchIceServers() ?: return fallbackIceServers()
        if (fetched.expiresAtMs > clockMs()) {
            synchronized(lock) {
                cachedServers = fetched.iceServers
                cachedExpiresAtMs = fetched.expiresAtMs
            }
        }
        return fetched.iceServers
    }

    private fun fetchIceServers(): FetchedIceConfig? {
        val token = runCatching { tokenProvider() }.getOrNull()
        val requestBuilder = Request.Builder()
            .url("$remoteCastBase/api/remote-cast/ice-servers")
            .get()
        if (!token.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer $token")
        }

        return runCatching {
            client.newCall(requestBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    Log.w(TAG, "ICE servers request failed: HTTP ${response.code}")
                    return null
                }
                val parsed = parseIceServersResponse(body)
                if (parsed == null) {
                    Log.w(TAG, "ICE servers response had no usable servers; falling back to STUN")
                } else {
                    Log.i(
                        TAG,
                        "Fetched ICE servers: count=${parsed.iceServers.size}, turnConfigured=${parsed.turnConfigured}, nodes=${parsed.nodes}, expiresAt=${parsed.expiresAtMs}",
                    )
                }
                parsed
            }
        }.onFailure { error ->
            Log.w(TAG, "ICE servers request error; falling back to STUN", error)
        }.getOrNull()
    }

    internal data class FetchedIceConfig(
        val iceServers: List<PeerConnection.IceServer>,
        val expiresAtMs: Long,
        val turnConfigured: Boolean,
        val nodes: List<String>,
    )

    companion object {
        private const val TAG = "BrowserCastIce"
        private const val DEFAULT_STUN_URL = "stun:stun.cloudflare.com:3478"

        fun fallbackIceServers(): List<PeerConnection.IceServer> = listOf(
            PeerConnection.IceServer.builder(DEFAULT_STUN_URL).createIceServer(),
        )

        internal fun parseIceServersResponse(jsonText: String): FetchedIceConfig? {
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
            val array = root.optJSONArray("iceServers") ?: return null
            val servers = buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val urls = extractUrls(item.opt("urls"))
                    if (urls.isEmpty()) continue
                    val builder = PeerConnection.IceServer.builder(urls)
                    val username = item.optString("username", "").trim()
                    val credential = item.optString("credential", "").trim()
                    if (username.isNotEmpty()) builder.setUsername(username)
                    if (credential.isNotEmpty()) builder.setPassword(credential)
                    add(builder.createIceServer())
                }
            }
            if (servers.isEmpty()) return null

            val expiresAtMs = root.optLong("expiresAt", 0L).let { raw ->
                // Support both epoch milliseconds and epoch seconds if returned.
                if (raw in 1L..9_999_999_999L) raw * 1000L else raw
            }
            val turnConfigured = root.optBoolean("turnConfigured", false)
            val nodesArray = root.optJSONArray("nodes")
            val nodes = buildList {
                if (nodesArray != null) {
                    for (i in 0 until nodesArray.length()) {
                        val node = nodesArray.optString(i, "").trim()
                        if (node.isNotEmpty()) add(node)
                    }
                }
            }
            return FetchedIceConfig(
                iceServers = servers,
                expiresAtMs = expiresAtMs,
                turnConfigured = turnConfigured,
                nodes = nodes,
            )
        }

        private fun extractUrls(raw: Any?): List<String> = when (raw) {
            is String -> listOf(raw.trim()).filter { it.isNotEmpty() }
            is JSONArray -> buildList {
                for (i in 0 until raw.length()) {
                    val value = raw.optString(i, "").trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
            else -> emptyList()
        }
    }
}
