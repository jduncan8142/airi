package dev.airi.app.triggers

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import dev.airi.app.AiriApp
import dev.airi.core.triggers.Crossing
import dev.airi.core.triggers.Place

/**
 * Optional: Google Play services geofencing. The only file that touches Google's library, and
 * nothing here runs until the owner opts in, apart from the "is it installed" check.
 */
object GooglePlaces {
    fun available(context: Context): Boolean = runCatching {
        GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    @SuppressLint("MissingPermission") // TriggerManager checks first
    fun start(context: Context, places: List<Place>, onResult: (error: String?) -> Unit) = runCatching {
        val fences = places.take(100).map { p ->
            Geofence.Builder()
                .setRequestId(p.id)
                .setCircularRegion(p.latitude, p.longitude, p.radiusM.toFloat())
                // Both directions, so the saved side stays right even if only one starts a run.
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setNotificationResponsiveness(60_000)
                .build()
        }
        val request = GeofencingRequest.Builder().setInitialTrigger(0).addGeofences(fences).build()
        val client = LocationServices.getGeofencingClient(context)
        // Clear first, so places that were deleted or moved don't linger.
        client.removeGeofences(intent(context)).addOnCompleteListener {
            runCatching {
                client.addGeofences(request, intent(context))
                    .addOnSuccessListener { onResult(null) }
                    .addOnFailureListener { onResult(it.message ?: "unknown error") }
            }.onFailure { onResult(it.message ?: "unknown error") }
        }
        Unit
    }.onFailure { onResult(it.message ?: "unknown error") }

    fun stop(context: Context) {
        runCatching { LocationServices.getGeofencingClient(context).removeGeofences(intent(context)) }
    }

    /** Mutable because Play services fills in the event; explicit, so only airi can receive it. */
    private fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, GoogleGeofenceReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )
}

class GoogleGeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val manager = (context.applicationContext as AiriApp).triggers
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            // e.g. location was switched off: Google drops the geofences.
            manager.onGoogleError("Google error ${event.errorCode}")
            return
        }
        val crossing = when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> Crossing.ARRIVE
            Geofence.GEOFENCE_TRANSITION_EXIT -> Crossing.LEAVE
            else -> return
        }
        manager.onGoogleCrossing(event.triggeringGeofences.orEmpty().map { it.requestId }, crossing)
    }
}
