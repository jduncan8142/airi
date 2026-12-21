package dev.airi.app

import android.content.Context
import dev.airi.core.AiriMode
import java.security.SecureRandom
import java.util.Base64

/**
 * Minimal settings store for the scaffold.
 * TODO(step 2): move the token to EncryptedSharedPreferences / Keystore-backed storage.
 */
class AiriSettings(context: Context) {
    private val prefs = context.getSharedPreferences("airi", Context.MODE_PRIVATE)

    var mode: AiriMode
        get() = AiriMode.valueOf(prefs.getString(KEY_MODE, AiriMode.USER.name)!!)
        set(value) = prefs.edit().putString(KEY_MODE, value.name).apply()

    val token: String
        get() = prefs.getString(KEY_TOKEN, null) ?: newToken().also {
            prefs.edit().putString(KEY_TOKEN, it).apply()
        }

    fun rotateToken(): String = newToken().also { prefs.edit().putString(KEY_TOKEN, it).apply() }

    private fun newToken(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private companion object {
        const val KEY_MODE = "mode"
        const val KEY_TOKEN = "token"
    }
}
