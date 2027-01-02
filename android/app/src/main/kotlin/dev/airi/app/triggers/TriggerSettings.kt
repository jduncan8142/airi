package dev.airi.app.triggers

import android.content.Context
import dev.airi.app.SecureStore
import dev.airi.core.LimitedAccess
import dev.airi.core.tools.ToolCatalog
import dev.airi.core.triggers.ClaudeTask
import dev.airi.core.triggers.Place
import dev.airi.core.triggers.Side
import dev.airi.core.triggers.TriggerEvent
import dev.airi.core.triggers.TriggerStore
import dev.airi.core.triggers.decodePlaces
import dev.airi.core.triggers.encodePlaces
import java.security.SecureRandom
import java.util.Base64

/** Trigger settings and state. Places and tokens are encrypted with a Keystore key. */
class TriggerSettings(context: Context) : TriggerStore {
    private val prefs = context.applicationContext.getSharedPreferences("airi_triggers", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()

    /** Opt-in: let Google Play services watch the places. Off unless the owner turns it on. */
    var useGoogle: Boolean
        get() = prefs.getBoolean("use_google", false)
        set(v) = prefs.edit().putBoolean("use_google", v).apply()

    var places: List<Place>
        get() = secret("places")?.let { runCatching { decodePlaces(it) }.getOrNull() }.orEmpty()
        set(v) = putSecret("places", encodePlaces(v))

    var task: ClaudeTask?
        get() {
            val url = secret("task_url") ?: return null
            val token = secret("task_token") ?: return null
            return runCatching { ClaudeTask(url, token) }.getOrNull()
        }
        set(v) {
            putSecret("task_url", v?.url)
            putSecret("task_token", v?.token)
        }

    /** Which side of each place the phone was last on. */
    var sides: Map<String, Side>
        get() = strings("sides").mapNotNull { (k, v) -> runCatching { k to Side.valueOf(v) }.getOrNull() }.toMap()
        set(v) = prefs.edit().putStringSet("sides", v.map { "${it.key}=${it.value}" }.toSet()).apply()

    override var lastFired: Map<String, Long>
        get() = strings("last_fired").mapNotNull { (k, v) -> v.toLongOrNull()?.let { k to it } }.toMap()
        set(v) = prefs.edit().putStringSet("last_fired", v.map { "${it.key}=${it.value}" }.toSet()).apply()

    // -- Limited token --

    override var accessUntilMs: Long
        get() = prefs.getLong("access_until", 0)
        set(v) = prefs.edit().putLong("access_until", v).apply()

    var limitedTools: Set<String>
        get() = prefs.getStringSet("limited_tools", setOf("device_info"))!!.filter { ToolCatalog.risk(it) != null }.toSet()
        set(v) = prefs.edit().putStringSet("limited_tools", v).apply()

    /** People a run may text or look up: number to label. */
    var people: Map<String, String>
        get() = secret("people")?.lines()?.mapNotNull { l ->
            l.split('\t', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
        }?.toMap().orEmpty()
        set(v) = putSecret("people", v.map { "${it.key}\t${it.value.replace(Regex("\\s+"), " ")}" }.joinToString("\n"))

    /** Null until the owner creates one. */
    @Volatile
    private var cachedToken: String? = secret("limited_token")
    val limitedToken: String? get() = cachedToken

    fun newLimitedToken(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).also {
            putSecret("limited_token", it)
            cachedToken = it
        }
    }

    fun deleteLimitedToken() {
        putSecret("limited_token", null)
        cachedToken = null
        accessUntilMs = 0
    }

    fun limitedAccess(): LimitedAccess? {
        val t = cachedToken ?: return null
        val left = accessUntilMs - System.currentTimeMillis()
        // The upper bound keeps a clock change from leaving the window open for longer.
        return LimitedAccess(t, limitedTools, enabled && left in 1..dev.airi.core.triggers.TriggerEngine.ACCESS_MS, people.keys)
    }

    // -- Log (names and times only, never positions) --

    val events: List<TriggerEvent>
        get() = prefs.getString("events", "")!!.lines().mapNotNull { l ->
            val f = l.split('\t')
            if (f.size == 4) f[0].toLongOrNull()?.let { TriggerEvent(it, f[1], f[2], f[3]) } else null
        }

    @Synchronized
    override fun log(event: TriggerEvent) {
        val line = listOf(event.timeMs, event.place, event.what, event.outcome).joinToString("\t")
        val kept = (listOf(line) + prefs.getString("events", "")!!.lines().filter { it.isNotEmpty() }).take(50)
        prefs.edit().putString("events", kept.joinToString("\n")).apply()
    }

    private fun strings(key: String) = prefs.getStringSet(key, emptySet())!!.mapNotNull { e ->
        e.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
    }

    private fun secret(key: String): String? = prefs.getString(key, null)?.let { SecureStore.decrypt(it) }

    private fun putSecret(key: String, value: String?) =
        prefs.edit().apply { if (value == null) remove(key) else putString(key, SecureStore.encrypt(value)) }.apply()
}
