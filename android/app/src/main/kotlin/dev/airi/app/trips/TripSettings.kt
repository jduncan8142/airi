package dev.airi.app.trips

import android.content.Context
import dev.airi.app.SecureStore
import dev.airi.core.LimitedAccess
import dev.airi.core.trips.GeoPoint
import dev.airi.core.trips.Home
import dev.airi.core.trips.Stop
import dev.airi.core.trips.Trip
import dev.airi.core.trips.decodeStops
import dev.airi.core.trips.decodeTrips
import dev.airi.core.trips.encodeStops
import dev.airi.core.trips.encodeTrips
import java.security.SecureRandom
import java.util.Base64

/** Automatic navigation settings and state. Everything about places is encrypted with a Keystore key. */
class TripSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("airi_trips", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()

    var home: Home?
        get() = secret("home")?.let { Home(it, point(secret("home_at"))) }
        set(v) {
            putSecret("home", v?.address)
            putSecret("home_at", v?.at?.let(::text))
        }

    /** Bluetooth address and name of the car. */
    var car: Pair<String, String>?
        get() = secret("car")?.split('\t', limit = 2)?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
        set(v) = putSecret("car", v?.let { "${it.first}\t${it.second}" })

    var trips: List<Trip>
        get() = secret("trips")?.let { runCatching { decodeTrips(it) }.getOrNull() }.orEmpty()
        set(v) = putSecret("trips", encodeTrips(v))

    var stops: List<Stop>
        get() = secret("stops")?.let(::decodeStops).orEmpty()
        set(v) = putSecret("stops", encodeStops(v))

    /** Where the phone is stopped now, so a restart doesn't count it as a new visit. */
    var current: GeoPoint?
        get() = point(secret("current"))
        set(v) = putSecret("current", v?.let(::text))

    /** What happened last, without addresses. */
    var lastEvent: String
        get() = prefs.getString("last_event", "")!!
        set(v) = prefs.edit().putString("last_event", v).apply()

    @Volatile
    private var cachedToken: String? = secret("token")
    val planningToken: String? get() = cachedToken

    fun newPlanningToken() {
        val t = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        putSecret("token", t)
        cachedToken = t
    }

    fun deletePlanningToken() {
        putSecret("token", null)
        cachedToken = null
    }

    /** The planning run can see and replace the trip list, and nothing else. */
    fun planningAccess(): LimitedAccess? =
        cachedToken?.let { LimitedAccess(it, setOf("trips_list", "trips_set"), enabled, caller = "planner") }

    private fun text(p: GeoPoint) = "${p.latitude},${p.longitude}"
    private fun point(s: String?) = s?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 2 }?.let { GeoPoint(it[0], it[1]) }

    private fun secret(key: String): String? = prefs.getString(key, null)?.let { SecureStore.decrypt(it) }

    private fun putSecret(key: String, value: String?) =
        prefs.edit().apply { if (value == null) remove(key) else putString(key, SecureStore.encrypt(value)) }.apply()
}
