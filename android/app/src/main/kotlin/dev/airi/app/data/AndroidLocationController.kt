package dev.airi.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import dev.airi.core.AiriToolException
import dev.airi.core.data.LocationController
import dev.airi.core.data.LocationFix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/** Platform LocationManager only (no Play Services dependency). Callers check permission first. */
@SuppressLint("MissingPermission")
class AndroidLocationController(private val context: Context) : LocationController {

    private val lm get() = context.getSystemService(LocationManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()

    private fun bestProvider(): String? {
        val enabled = lm.getProviders(true)
        return when {
            Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in enabled -> LocationManager.FUSED_PROVIDER
            LocationManager.GPS_PROVIDER in enabled -> LocationManager.GPS_PROVIDER
            LocationManager.NETWORK_PROVIDER in enabled -> LocationManager.NETWORK_PROVIDER
            else -> enabled.firstOrNull { it != LocationManager.PASSIVE_PROVIDER }
        }
    }

    private fun lastKnown(): Location? =
        lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }

    private suspend fun current(provider: String, timeoutMs: Long): Location? {
        val signal = CancellationSignal()
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { signal.cancel() }
                lm.getCurrentLocation(provider, signal, executor) { loc -> if (cont.isActive) cont.resume(loc) }
            }
        }.also { if (it == null) signal.cancel() }
    }

    override suspend fun get(fresh: Boolean, timeoutMs: Long, geocode: Boolean): LocationFix {
        if (!lm.isLocationEnabled) throw AiriToolException("LOCATION_OFF", "Location is turned off on the device")
        val loc = if (fresh) {
            val provider = bestProvider() ?: throw AiriToolException("LOCATION_OFF", "No location provider is enabled")
            current(provider, timeoutMs) ?: lastKnown()
        } else {
            lastKnown() ?: bestProvider()?.let { current(it, timeoutMs) }
        } ?: throw AiriToolException(
            "NO_FIX",
            "No location fix. If airi is in the background, location must be set to 'Allow all the time'.",
        )
        return LocationFix(
            latitude = loc.latitude,
            longitude = loc.longitude,
            accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
            altitudeM = if (loc.hasAltitude()) loc.altitude else null,
            speedMps = if (loc.hasSpeed()) loc.speed else null,
            bearingDeg = if (loc.hasBearing()) loc.bearing else null,
            timeMs = loc.time,
            provider = loc.provider,
            address = if (geocode) reverse(loc) else null,
        )
    }

    private suspend fun reverse(loc: Location): String? {
        if (!Geocoder.isPresent()) return null
        val g = Geocoder(context, Locale.getDefault())
        val addr: Address? = if (Build.VERSION.SDK_INT >= 33) {
            withTimeoutOrNull(5_000) {
                suspendCancellableCoroutine { cont ->
                    g.getFromLocation(loc.latitude, loc.longitude, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) {
                            if (cont.isActive) cont.resume(addresses.firstOrNull())
                        }

                        override fun onError(errorMessage: String?) {
                            if (cont.isActive) cont.resume(null)
                        }
                    })
                }
            }
        } else {
            withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                runCatching { g.getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull() }.getOrNull()
            }
        }
        return addr?.let { a -> (0..a.maxAddressLineIndex).joinToString(", ") { a.getAddressLine(it) } }
    }
}
