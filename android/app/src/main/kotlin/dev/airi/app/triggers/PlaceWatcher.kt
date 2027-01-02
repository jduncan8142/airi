package dev.airi.app.triggers

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Looper
import dev.airi.core.triggers.Crossing
import dev.airi.core.triggers.Fix
import dev.airi.core.triggers.Place
import dev.airi.core.triggers.PlaceTracker
import dev.airi.core.triggers.Side

/**
 * Watches places with Android's own location service: no Google Play services needed.
 *
 * Runs inside airi's foreground service, so Android doesn't limit it to a few updates an hour.
 * To save battery it asks for coarse power, checks less often when far from every place, and
 * when the phone is still waits for the low-power motion sensor. Main thread only.
 */
@SuppressLint("MissingPermission") // TriggerManager checks first
class PlaceWatcher(
    context: Context,
    private val tracker: PlaceTracker,
    private val onSides: (Map<String, Side>) -> Unit,
    private val onCrossing: (Place, Crossing) -> Unit,
) {
    private val lm = context.getSystemService(LocationManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val motion: Sensor? = sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
    private var interval = 0L
    private var armed = false

    private val listener = LocationListener { loc ->
        if (!loc.hasAccuracy()) return@LocationListener
        val fix = Fix(loc.latitude, loc.longitude, loc.accuracy.toDouble(), loc.time)
        val before = tracker.sides
        val crossings = tracker.onFix(fix, System.currentTimeMillis())
        if (tracker.sides != before) onSides(tracker.sides)
        crossings.forEach { (p, c) -> onCrossing(p, c) }
        reschedule()
    }

    private val onMotion = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            armed = false // one-shot sensor
            tracker.onMotion()
            reschedule()
        }
    }

    /** Returns the provider in use, or null if this phone has none. */
    fun start(): String? {
        val p = provider() ?: return null
        interval = 0
        reschedule()
        return p
    }

    fun stop() {
        lm.removeUpdates(listener)
        if (armed) motion?.let { sensors.cancelTriggerSensor(onMotion, it) }
        armed = false
    }

    private fun reschedule() {
        if (tracker.still && !armed && motion != null) armed = sensors.requestTriggerSensor(onMotion, motion)
        val next = tracker.nextCheckMs(canWakeOnMotion = armed)
        // Small changes aren't worth a new request.
        if (interval != 0L && next in interval * 3 / 4..interval * 5 / 4) return
        val provider = provider() ?: return
        interval = next
        // A new request replaces the one already held by this listener, provider by provider.
        if (Build.VERSION.SDK_INT >= 31) {
            // Without a network provider only GPS can answer, and it needs to be asked for.
            val quality = if (LocationManager.NETWORK_PROVIDER in lm.allProviders) {
                LocationRequest.QUALITY_BALANCED_POWER_ACCURACY
            } else {
                LocationRequest.QUALITY_HIGH_ACCURACY
            }
            val req = LocationRequest.Builder(next).setQuality(quality)
                .setMinUpdateIntervalMillis(minOf(next, 60_000L)) // accept fixes other apps already paid for
                .build()
            lm.requestLocationUpdates(provider, req, mainExecutor, listener)
        } else {
            lm.requestLocationUpdates(provider, next, 0f, listener, Looper.getMainLooper())
        }
    }

    private val mainExecutor = context.mainExecutor

    private fun provider(): String? {
        val all = lm.allProviders
        return when {
            Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in all -> LocationManager.FUSED_PROVIDER
            LocationManager.NETWORK_PROVIDER in all -> LocationManager.NETWORK_PROVIDER
            LocationManager.GPS_PROVIDER in all -> LocationManager.GPS_PROVIDER
            else -> null
        }
    }
}
