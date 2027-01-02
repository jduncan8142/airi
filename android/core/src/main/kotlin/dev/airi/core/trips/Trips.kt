package dev.airi.core.trips

import dev.airi.core.triggers.Fix
import dev.airi.core.triggers.distanceM
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.math.max

data class GeoPoint(val latitude: Double, val longitude: Double)

/** An upcoming destination, found by Claude. [at] is looked up on the phone and may stay null. */
data class Trip(val title: String, val address: String, val startsMs: Long, val at: GeoPoint? = null, val done: Boolean = false) {
    init {
        require(title.isNotBlank() && title.length <= 80 && title.none { it.isISOControl() }) { "title must be 1 to 80 characters on one line" }
        require(address.isNotBlank() && address.length <= 200 && address.none { it.isISOControl() }) { "address must be 1 to 200 characters on one line" }
    }

    fun sameAs(o: Trip) = address == o.address && startsMs == o.startsMs
}

/** Stored on the phone; agents see only what they set. */
interface TripController {
    suspend fun list(): List<Trip>

    /** Replaces the plan. Trips already started stay marked as done. */
    suspend fun set(trips: List<Trip>)
}

/** Somewhere the phone stayed for a while. Never leaves the phone. */
data class Stop(val at: GeoPoint, val visits: Int, val lastMs: Long)

/**
 * Learns where the phone stays and notices when it drives away from there. Not thread-safe.
 */
class StopTracker(stops: List<Stop> = emptyList(), current: GeoPoint? = null) {
    private val all = stops.toMutableList()
    private var anchor: Fix? = null
    private var last: Fix? = null
    private var awayFixes = 0
    private var carMs = -CAR_MS

    /** The stop the phone is at, until it leaves. */
    var current: Stop? = current?.let { near(it, all) }
        private set

    val stops: List<Stop> get() = all.toList()

    /** Returns the stop the phone just drove away from, or null. */
    fun onFix(f: Fix, speedMps: Double?): Stop? {
        val prev = last
        if (f.timeMs <= (prev?.timeMs ?: 0) || f.accuracyM > SAME_PLACE_M) return null
        last = f
        // Network fixes carry no speed, so work it out from the previous one.
        val speed = speedMps ?: prev?.let {
            (distanceM(it.latitude, it.longitude, f.latitude, f.longitude) - it.accuracyM - f.accuracyM) / ((f.timeMs - it.timeMs) / 1000.0)
        } ?: 0.0
        val here = GeoPoint(f.latitude, f.longitude)
        val a = anchor
        if (a == null || distanceM(a.latitude, a.longitude, f.latitude, f.longitude) > max(150.0, f.accuracyM)) anchor = f

        current?.let { c ->
            if (meters(c.at, here) - f.accuracyM < LEFT_M) {
                awayFixes = 0
                return null
            }
            awayFixes++
            // One fast fix, or several slower ones: a walk shouldn't open Maps straight away.
            val driving = speed >= DRIVING_MPS
            if (!driving && awayFixes < 3) return null
            current = null
            awayFixes = 0
            val told = f.timeMs - carMs < CAR_MS
            return if (driving && !told) c else null
        }

        val start = anchor!!
        if (f.timeMs - start.timeMs >= STAY_MS) {
            val at = GeoPoint(start.latitude, start.longitude)
            val known = near(at, all)
            val now = Stop(known?.at ?: at, (known?.visits ?: 0) + 1, f.timeMs)
            if (known != null) all.remove(known)
            all += now
            if (all.size > MAX_STOPS) all.remove(all.minBy { it.lastMs })
            current = now
        }
        return null
    }

    /** The car connected, so the phone is about to leave [current]. Each departure is reported once. */
    fun onCar(nowMs: Long): Stop? {
        val c = current ?: return null
        if (nowMs - carMs < CAR_MS) return null
        carMs = nowMs
        return c
    }

    private var motionMs = 0L

    /** The motion sensor fired: watch closely for a while. */
    fun onMotion(nowMs: Long) { motionMs = nowMs }

    /** Parked: nothing to check until the phone moves. */
    fun still(nowMs: Long) = current != null && awayFixes == 0 && nowMs - motionMs > 600_000

    fun nextCheckMs(nowMs: Long, canWakeOnMotion: Boolean): Long = when {
        still(nowMs) -> if (canWakeOnMotion) 1_800_000 else 300_000
        current != null -> 60_000
        else -> 120_000
    }

    private companion object {
        const val STAY_MS = 600_000L
        const val LEFT_M = 250.0
        const val DRIVING_MPS = 6.0
        const val MAX_STOPS = 500
        const val CAR_MS = 1_200_000L
    }
}

data class Home(val address: String, val at: GeoPoint?)

/** Two points closer than this are the same place. */
const val SAME_PLACE_M = 250.0

internal fun meters(a: GeoPoint, b: GeoPoint) = distanceM(a.latitude, a.longitude, b.latitude, b.longitude)

fun near(p: GeoPoint, stops: List<Stop>): Stop? = stops.minByOrNull { meters(it.at, p) }?.takeIf { meters(it.at, p) <= SAME_PLACE_M }

sealed interface NavAction {
    /** [trip] null means home. [ask]: wait for a tap, always so when [lowBattery]. */
    data class Go(val address: String, val label: String, val trip: Trip?, val ask: Boolean, val lowBattery: Boolean) : NavAction

    data class Nothing(val why: String) : NavAction
}

/**
 * What to do when the owner drives off. Navigation starts for a destination they haven't been
 * to, or when leaving a place they hadn't been to before. Routine trips are left alone.
 */
fun planDeparture(
    nowMs: Long,
    from: Stop?,
    stops: List<Stop>,
    trips: List<Trip>,
    home: Home?,
    batteryPct: Int,
    plugged: Boolean,
): NavAction {
    // The stop being left was counted on arrival, so one visit means it was new.
    val fromNew = from != null && from.visits <= 1
    val low = !plugged && batteryPct < 40
    fun here(t: Trip) = t.at != null && from != null && meters(t.at, from.at) <= SAME_PLACE_M
    val trip = trips.filter { !it.done && !here(it) && timely(it, nowMs, from) }.minByOrNull { it.startsMs }
    if (trip != null) {
        val known = trip.at != null && near(trip.at, stops) != null
        return if (!known || fromNew) NavAction.Go(trip.address, trip.title, trip, ask = low, lowBattery = low)
        else NavAction.Nothing("known route")
    }
    // Nothing planned. Going home is a guess, so it is always a question.
    val atHome = home?.at != null && from != null && meters(home.at, from.at) <= SAME_PLACE_M
    if (fromNew && home != null && !atHome) return NavAction.Go(home.address, "Home", null, ask = true, lowBattery = low)
    return NavAction.Nothing(if (fromNew) "no destination" else "known place, nothing planned")
}

/** Close enough to the start that leaving now probably means going there. */
private fun timely(t: Trip, nowMs: Long, from: Stop?): Boolean {
    val driveMs = if (t.at != null && from != null) (meters(t.at, from.at) * 1.3 / 15.0 * 1000).toLong() else 1_800_000L
    return nowMs in (t.startsMs - driveMs * 3 / 2 - 2_700_000L)..(t.startsMs + 1_800_000L)
}

fun encodeTrips(trips: List<Trip>): String = JsonArray(
    trips.map {
        buildJsonObject {
            put("title", it.title); put("address", it.address); put("starts", it.startsMs); put("done", if (it.done) 1 else 0)
            put("lat", it.at?.latitude); put("lon", it.at?.longitude)
        }
    },
).toString()

fun decodeTrips(json: String): List<Trip> = Json.parseToJsonElement(json).jsonArray.map { e ->
    val o = e.jsonObject
    fun p(k: String) = o.getValue(k).jsonPrimitive
    val lat = o["lat"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.doubleOrNull
    val lon = o["lon"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.doubleOrNull
    Trip(p("title").content, p("address").content, p("starts").long, if (lat != null && lon != null) GeoPoint(lat, lon) else null, p("done").int == 1)
}

fun encodeStops(stops: List<Stop>): String = stops.joinToString("\n") { "${it.at.latitude},${it.at.longitude},${it.visits},${it.lastMs}" }

fun decodeStops(s: String): List<Stop> = s.lines().mapNotNull { l ->
    val f = l.split(',')
    runCatching { Stop(GeoPoint(f[0].toDouble(), f[1].toDouble()), f[2].toInt(), f[3].toLong()) }.getOrNull()
}
