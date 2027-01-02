package dev.airi.core.triggers

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class Crossing(val word: String) { ARRIVE("arrived"), LEAVE("left") }

data class Place(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusM: Int = 200,
    val onArrive: Boolean = true,
    val onLeave: Boolean = false,
    val cooldownMin: Int = 30,
) {
    init {
        require(name.isNotBlank() && name.length <= 60 && name.none { it.isISOControl() }) { "Name must be 1 to 60 characters on one line" }
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0) { "Latitude or longitude is out of range" }
        require(radiusM in MIN_RADIUS_M..MAX_RADIUS_M) { "Radius must be $MIN_RADIUS_M to $MAX_RADIUS_M m" }
        require(cooldownMin in 0..1440) { "Cooldown must be 0 to 1440 minutes" }
        require(onArrive || onLeave) { "Choose arrive, leave or both" }
    }

    fun wants(c: Crossing) = if (c == Crossing.ARRIVE) onArrive else onLeave

    companion object {
        const val MIN_RADIUS_M = 150
        const val MAX_RADIUS_M = 50_000
    }
}

fun encodePlaces(places: List<Place>): String = JsonArray(
    places.map {
        buildJsonObject {
            put("id", it.id); put("name", it.name); put("lat", it.latitude); put("lon", it.longitude)
            put("radius", it.radiusM); put("arrive", it.onArrive); put("leave", it.onLeave); put("cooldown", it.cooldownMin)
        }
    },
).toString()

fun decodePlaces(json: String): List<Place> = Json.parseToJsonElement(json).jsonArray.map { e ->
    val o = e.jsonObject
    fun p(k: String) = o.getValue(k).jsonPrimitive
    Place(
        p("id").content, p("name").content, p("lat").double, p("lon").double,
        p("radius").int, p("arrive").boolean, p("leave").boolean, p("cooldown").int,
    )
}

data class Fix(val latitude: Double, val longitude: Double, val accuracyM: Double, val timeMs: Long)

/** Great-circle distance in metres. */
fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
    return 2 * 6_371_000.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
}

enum class Side { INSIDE, OUTSIDE }

/**
 * Turns location fixes into arrive/leave crossings, without Google Play services.
 *
 * Network fixes jump around, so a crossing needs two fixes in a row that agree, and the edge
 * of a place has a dead band where nothing changes. [sides] is saved across restarts so that a
 * reboot neither repeats nor loses a crossing. Not thread-safe; call it from one thread.
 */
class PlaceTracker(places: List<Place>, sides: Map<String, Side> = emptyMap()) {
    private val places = places.toList()
    private val side = sides.filterKeys { id -> places.any { it.id == id } }.toMutableMap()
    private val pending = mutableMapOf<String, Side>()
    private var last: Fix? = null
    private var anchor: Fix? = null

    val sides: Map<String, Side> get() = side.toMap()

    /** True once the phone has stayed within ~100 m for five minutes. */
    val still: Boolean
        get() {
            val a = anchor ?: return false
            val l = last ?: return false
            return l.timeMs - a.timeMs >= STILL_AFTER_MS
        }

    fun onFix(fix: Fix, nowMs: Long): List<Pair<Place, Crossing>> {
        if (nowMs - fix.timeMs > MAX_FIX_AGE_MS || fix.timeMs <= (last?.timeMs ?: 0)) return emptyList()
        last = fix
        val a = anchor
        if (a == null || distanceM(a.latitude, a.longitude, fix.latitude, fix.longitude) > max(STILL_RADIUS_M, fix.accuracyM)) anchor = fix

        val out = mutableListOf<Pair<Place, Crossing>>()
        for (p in places) {
            val seen = classify(p, fix)
            val current = side[p.id]
            when {
                seen == null -> Unit // too vague, or in the dead band: keep whatever we had
                current == null -> side[p.id] = seen // first sighting is a baseline, never a crossing
                seen == current -> pending.remove(p.id)
                pending[p.id] != seen -> pending[p.id] = seen
                else -> {
                    pending.remove(p.id)
                    side[p.id] = seen
                    out += p to if (seen == Side.INSIDE) Crossing.ARRIVE else Crossing.LEAVE
                }
            }
        }
        return out
    }

    /** A crossing reported by another detector (Google's). Returns false if it's already known. */
    fun onReported(placeId: String, crossing: Crossing): Boolean {
        if (places.none { it.id == placeId }) return false
        val now = if (crossing == Crossing.ARRIVE) Side.INSIDE else Side.OUTSIDE
        pending.remove(placeId)
        return side.put(placeId, now) != now
    }

    /** The motion sensor fired: go back to frequent checks. */
    fun onMotion() {
        anchor = null
    }

    /**
     * How long until the next check. The further the nearest edge, the longer the wait; a phone
     * that isn't moving waits longest, if [canWakeOnMotion] lets it react when it starts to move.
     */
    fun nextCheckMs(canWakeOnMotion: Boolean): Long {
        if (pending.isNotEmpty()) return CONFIRM_MS
        val l = last ?: return CONFIRM_MS
        if (still && canWakeOnMotion) return MAX_CHECK_MS
        val edge = places.minOfOrNull {
            kotlin.math.abs(distanceM(it.latitude, it.longitude, l.latitude, l.longitude) - it.radiusM) - l.accuracyM
        } ?: return MAX_CHECK_MS
        return (edge / FAST_MPS * 1000).toLong().coerceIn(MIN_CHECK_MS, MAX_CHECK_MS)
    }

    private fun classify(p: Place, f: Fix): Side? {
        val d = distanceM(p.latitude, p.longitude, f.latitude, f.longitude)
        return when {
            // However vague the fix, this is certain.
            d - 2 * f.accuracyM > p.radiusM + EDGE_M -> Side.OUTSIDE
            f.accuracyM > p.radiusM -> null
            d <= p.radiusM -> Side.INSIDE
            d > p.radiusM + max(EDGE_M, f.accuracyM) -> Side.OUTSIDE
            else -> null
        }
    }

    companion object {
        const val MIN_CHECK_MS = 120_000L
        const val MAX_CHECK_MS = 900_000L
        const val CONFIRM_MS = 60_000L
        private const val MAX_FIX_AGE_MS = 300_000L
        private const val STILL_AFTER_MS = 300_000L
        private const val STILL_RADIUS_M = 100.0
        private const val EDGE_M = 50.0
        private const val FAST_MPS = 35.0 // ~125 km/h
    }
}
