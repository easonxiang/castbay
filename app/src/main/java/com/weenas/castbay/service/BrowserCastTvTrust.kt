package com.weenas.castbay.service

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class BrowserCastTrustedAccount(
    val pairwiseId: String,
    val version: Int,
    val displayName: String,
    val avatarUrl: String?
)

internal object BrowserCastTrustPolicy {
    fun isAllowed(
        pairwiseId: String?,
        version: Int?,
        local: List<BrowserCastTrustedAccount>,
        remote: List<RemoteBrowserCastGrant>
    ): Boolean {
        if (pairwiseId.isNullOrBlank() || version == null || version < 1) return false
        return local.any { it.pairwiseId == pairwiseId && it.version == version } &&
            remote.any { it.pairwiseId == pairwiseId && it.version == version }
    }
}

internal data class RemoteBrowserCastGrant(val pairwiseId: String, val version: Int)

/** AndroidKeyStore identity and the short-lived server session used only by browser casting. */
internal class BrowserCastTvIdentity(
    context: Context,
    private val baseUrl: String,
    private val client: OkHttpClient
) {
    @Volatile private var sessionToken: String? = null
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun authenticate(): String? = runCatching {
        val keyPair = getOrCreateKeyPair()
        val spki = Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP)
        val challenge = post("/api/remote-cast/tv/challenge", JSONObject()
            .put("publicKeySpki", spki)
            .put("displayName", android.os.Build.MODEL.orEmpty().take(80)))
            .use { response ->
                if (!response.isSuccessful) return null
                JSONObject(response.body?.string().orEmpty())
            }
        val challengeId = challenge.getString("challengeId")
        val challengeText = challenge.getString("challengeText")
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keyPair.private)
            update(challengeText.toByteArray(Charsets.UTF_8))
            sign()
        }
        val token = post("/api/remote-cast/tv/authenticate", JSONObject()
            .put("publicKeySpki", spki)
            .put("challengeId", challengeId)
            .put("signatureDer", Base64.encodeToString(signature, Base64.NO_WRAP)))
            .use { response ->
                if (!response.isSuccessful) return null
                JSONObject(response.body?.string().orEmpty()).getString("tvSessionToken")
            }
        if (token.isBlank()) return null
        sessionToken = token
        token
    }.getOrNull()

    fun activeSession(): String? = sessionToken

    fun grants(token: String? = sessionToken): List<RemoteBrowserCastGrant>? {
        val activeToken = token ?: return null
        return runCatching {
            val request = Request.Builder().url("$baseUrl/api/remote-cast/tv/grants")
                .header("Authorization", "Bearer $activeToken").get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val array = JSONObject(response.body?.string().orEmpty()).optJSONArray("grants") ?: JSONArray()
                (0 until array.length()).mapNotNull { index ->
                    val item = array.optJSONObject(index) ?: return@mapNotNull null
                    val pairwiseId = item.optString("pairwiseId").takeIf { it.matches(PAIRWISE_ID) } ?: return@mapNotNull null
                    val version = item.optInt("version", 0).takeIf { it > 0 } ?: return@mapNotNull null
                    RemoteBrowserCastGrant(pairwiseId, version)
                }
            }
        }.getOrNull()
    }

    fun revoke(pairwiseId: String, token: String? = sessionToken): Boolean {
        fun send(activeToken: String): Int? = runCatching {
            val request = Request.Builder().url("$baseUrl/api/remote-cast/tv/revoke")
                .header("Authorization", "Bearer $activeToken")
                .post(JSONObject().put("pairwiseId", pairwiseId).toString().toRequestBody(jsonType)).build()
            client.newCall(request).execute().use { it.code }
        }.getOrNull()
        val firstToken = token ?: authenticate() ?: return false
        val firstStatus = send(firstToken)
        if (firstStatus == 401) {
            val refreshed = authenticate() ?: return false
            return send(refreshed) in 200..299
        }
        return firstStatus in 200..299
    }

    private fun post(path: String, body: JSONObject): okhttp3.Response {
        val request = Request.Builder().url("$baseUrl$path")
            .post(body.toString().toRequestBody(jsonType)).build()
        return client.newCall(request).execute()
    }

    private fun getOrCreateKeyPair(): KeyPair {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        val existing = keyStore.getCertificate(KEY_ALIAS)?.publicKey
        val privateKey = keyStore.getKey(KEY_ALIAS, null) as? java.security.PrivateKey
        if (existing != null && privateKey != null) return KeyPair(existing, privateKey)
        keyStore.deleteEntry(KEY_ALIAS)
        return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEY_STORE).run {
            initialize(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(false)
                .build())
            generateKeyPair()
        }
    }

    companion object {
        private const val KEY_ALIAS = "castbay.remote-cast.tv-identity.v1"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private val PAIRWISE_ID = Regex("[A-Za-z0-9_-]{40,64}")
    }
}

/** Only pairwise account identifiers and display metadata are persisted; never an account subject. */
internal class BrowserCastTvTrustStore(context: Context) {
    private val preferences: SharedPreferences = context.applicationContext
        .getSharedPreferences("browser_cast_trusted_accounts", Context.MODE_PRIVATE)

    @Synchronized
    fun load(): List<BrowserCastTrustedAccount> = runCatching {
        val items = JSONArray(preferences.getString(KEY, "[]"))
        (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val pairwiseId = item.optString("pairwiseId").takeIf { it.matches(PAIRWISE_ID) } ?: return@mapNotNull null
            val version = item.optInt("version").takeIf { it > 0 } ?: return@mapNotNull null
            val name = item.optString("displayName").takeBrowserCastCodePoints(80)
            val avatar = item.optString("avatarUrl").takeIf { BrowserCastReceiver.isValidAvatarUrl(it) }
            BrowserCastTrustedAccount(pairwiseId, version, name, avatar)
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun find(pairwiseId: String): BrowserCastTrustedAccount? = load().firstOrNull { it.pairwiseId == pairwiseId }

    @Synchronized
    fun allow(pairwiseId: String, version: Int, requester: BrowserCastRequester) {
        if (!pairwiseId.matches(PAIRWISE_ID) || version < 1) return
        val account = BrowserCastTrustedAccount(
            pairwiseId = pairwiseId,
            version = version,
            displayName = requester.displayName.orEmpty().trim().takeBrowserCastCodePoints(80),
            avatarUrl = requester.avatarUrl?.takeIf { BrowserCastReceiver.isValidAvatarUrl(it) }
        )
        save(load().filterNot { it.pairwiseId == pairwiseId } + account)
    }

    @Synchronized
    fun remove(pairwiseId: String) = save(load().filterNot { it.pairwiseId == pairwiseId })

    /** Revoke stale local entries. A server grant alone never creates local TV trust. */
    @Synchronized
    fun reconcile(remote: List<RemoteBrowserCastGrant>) {
        val active = remote.associate { it.pairwiseId to it.version }
        save(load().filter { active[it.pairwiseId] == it.version })
    }

    private fun save(accounts: List<BrowserCastTrustedAccount>) {
        val array = JSONArray()
        accounts.forEach { account ->
            array.put(JSONObject().put("pairwiseId", account.pairwiseId).put("version", account.version)
                .put("displayName", account.displayName).put("avatarUrl", account.avatarUrl))
        }
        preferences.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "accounts"
        val PAIRWISE_ID = Regex("[A-Za-z0-9_-]{40,64}")
    }
}
