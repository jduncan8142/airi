package dev.airi.app

import android.content.Context
import dev.airi.core.AiriMode
import dev.airi.core.policy.Decision
import dev.airi.core.policy.OwnerActivePolicy
import dev.airi.core.policy.PolicyConfig
import java.security.SecureRandom
import java.util.Base64

/**
 * Settings store. SharedPreferences reads are cached in memory, so the policy can read
 * these on every tool call.
 * The bearer token is stored encrypted with a Keystore key (see [SecureStore]).
 */
class AiriSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("airi", Context.MODE_PRIVATE)

    var mode: AiriMode
        get() = AiriMode.valueOf(prefs.getString(KEY_MODE, AiriMode.USER.name)!!)
        set(value) = prefs.edit().putString(KEY_MODE, value.name).apply()

    var paused: Boolean
        get() = prefs.getBoolean(KEY_PAUSED, false)
        set(value) = prefs.edit().putBoolean(KEY_PAUSED, value).apply()

    var ownerActivePolicy: OwnerActivePolicy
        get() = OwnerActivePolicy.valueOf(prefs.getString(KEY_OWNER_POLICY, OwnerActivePolicy.HOLD.name)!!)
        set(value) = prefs.edit().putString(KEY_OWNER_POLICY, value.name).apply()

    /** Per-tool overrides, stored as "tool=DECISION" strings. */
    var overrides: Map<String, Decision>
        get() = prefs.getStringSet(KEY_OVERRIDES, emptySet())!!.mapNotNull { e ->
            val (tool, d) = e.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            runCatching { tool to Decision.valueOf(d) }.getOrNull()
        }.toMap()
        set(value) = prefs.edit().putStringSet(KEY_OVERRIDES, value.map { "${it.key}=${it.value.name}" }.toSet()).apply()

    fun policyConfig() = PolicyConfig(mode = mode, overrides = overrides, ownerActivePolicy = ownerActivePolicy)

    var setupDone: Boolean
        get() = prefs.getBoolean(KEY_SETUP_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_SETUP_DONE, value).apply()

    /** Listen on all interfaces instead of loopback only. Plain HTTP: trusted networks only. */
    var lanEnabled: Boolean
        get() = prefs.getBoolean(KEY_LAN, false)
        set(value) = prefs.edit().putBoolean(KEY_LAN, value).apply()

    val token: String
        @Synchronized get() {
            prefs.getString(KEY_TOKEN_ENC, null)?.let { SecureStore.decrypt(it) }?.let { return it }
            // Migrate a plaintext token from v0.1, or mint a new one if the key was lost.
            val t = prefs.getString(KEY_TOKEN, null) ?: newToken()
            prefs.edit().putString(KEY_TOKEN_ENC, SecureStore.encrypt(t)).remove(KEY_TOKEN).apply()
            return t
        }

    @Synchronized
    fun rotateToken(): String = newToken().also {
        prefs.edit().putString(KEY_TOKEN_ENC, SecureStore.encrypt(it)).remove(KEY_TOKEN).apply()
    }

    private fun newToken(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private companion object {
        const val KEY_MODE = "mode"
        const val KEY_TOKEN = "token"
        const val KEY_PAUSED = "paused"
        const val KEY_OWNER_POLICY = "owner_policy"
        const val KEY_OVERRIDES = "overrides"
        const val KEY_TOKEN_ENC = "token_enc"
        const val KEY_SETUP_DONE = "setup_done"
        const val KEY_LAN = "lan"
    }
}
