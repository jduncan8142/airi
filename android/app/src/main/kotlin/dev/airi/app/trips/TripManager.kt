package dev.airi.app.trips

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Geocoder
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import dev.airi.app.AiriAccessibilityService
import dev.airi.app.AiriSettings
import dev.airi.app.triggers.PlaceWatcher
import dev.airi.core.triggers.Place
import dev.airi.core.trips.GeoPoint
import dev.airi.core.trips.Home
import dev.airi.core.trips.NavAction
import dev.airi.core.trips.Stop
import dev.airi.core.trips.StopTracker
import dev.airi.core.trips.Trip
import dev.airi.core.trips.TripController
import dev.airi.core.trips.near
import dev.airi.core.trips.planDeparture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Opens navigation when the owner drives off to somewhere new, or from somewhere new.
 *
 * The car connecting over Bluetooth is the main sign of driving; movement is the backup.
 * Runs while airi's service is up. The tracker is only touched on the main thread.
 */
class TripManager(
    private val context: Context,
    private val settings: AiriSettings,
    private val triggerPlaces: () -> List<Place>,
) : TripController {
    val config = TripSettings(context)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tripLock = Mutex()

    private var serviceUp = false
    private var tracker: StopTracker? = null
    private var watcher: PlaceWatcher? = null
    private var listening = false

    /** One line for the settings screen. */
    @Volatile
    var status = "Off"
        private set

    fun start() = main.post { if (!serviceUp) { serviceUp = true; apply() } }

    fun stop() = main.post { serviceUp = false; apply() }

    /** Call after any settings change. */
    fun reload() = main.post { apply() }

    fun hasLocation() = granted(Manifest.permission.ACCESS_FINE_LOCATION) && granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    fun hasBluetooth() = Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT)

    private fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun apply() {
        watcher?.stop()
        watcher = null
        tracker = null
        if (listening) context.unregisterReceiver(bluetooth)
        listening = false
        status = when {
            !config.enabled -> "Off"
            !serviceUp -> "Waiting: airi's server is stopped"
            !hasLocation() -> "Waiting: needs location set to \"Allow all the time\""
            !granted(Manifest.permission.POST_NOTIFICATIONS) && Build.VERSION.SDK_INT >= 33 -> "Waiting: needs permission to show notifications"
            else -> ""
        }
        if (status.isNotEmpty()) return

        // Places set up as triggers are known places from the start.
        val stops = config.stops
        val known = triggerPlaces().map { GeoPoint(it.latitude, it.longitude) }.filter { near(it, stops) == null }
            .map { Stop(it, 2, System.currentTimeMillis()) }
        val t = StopTracker(stops + known, config.current)
        tracker = t
        val w = PlaceWatcher(
            context,
            still = { t.still(System.currentTimeMillis()) },
            nextCheckMs = { t.nextCheckMs(System.currentTimeMillis(), it) },
            onMoved = { t.onMotion(System.currentTimeMillis()) },
        ) { fix, loc ->
            val before = t.current
            val left = t.onFix(fix, if (loc.hasSpeed()) loc.speed.toDouble() else null)
            if (t.current != before) {
                config.stops = t.stops
                config.current = t.current?.at
            }
            if (left != null) departed(left, t.stops)
        }
        val provider = runCatching { w.start() }.onFailure { Log.w("airi", "trip watcher", it) }.getOrNull()
        watcher = w

        val car = config.car
        if (car != null && hasBluetooth()) {
            // Sent by the Bluetooth app, so the receiver has to be exported. Only the system may send this broadcast.
            val filter = IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED)
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(bluetooth, filter, Context.RECEIVER_EXPORTED)
            else context.registerReceiver(bluetooth, filter)
            listening = true
        }
        status = when {
            provider == null -> "Not working: this phone has no usable location source"
            listening -> "On, watching for ${car!!.second} and movement"
            else -> "On, watching for movement only"
        }
    }

    private val bluetooth = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
            if (!device.address.equals(config.car?.first, ignoreCase = true)) return
            val t = tracker ?: return
            t.onCar(System.currentTimeMillis())?.let { departed(it, t.stops) }
        }
    }

    private fun departed(from: Stop, stops: List<Stop>) {
        if (settings.paused) return
        val lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "airi:trip")
        lock.acquire(60_000)
        scope.launch {
            try {
                val action = tripLock.withLock {
                    val now = System.currentTimeMillis()
                    val trips = locate(config.trips.filter { it.startsMs > now - 86_400_000 })
                    val a = planDeparture(now, from, stops, trips, home(), battery(), plugged())
                    // Offered once; a refusal shouldn't come back at the next stop.
                    config.trips = trips.map { if (a is NavAction.Go && a.trip == it) it.copy(done = true) else it }
                    a
                }
                when (action) {
                    is NavAction.Nothing -> note("drove off: ${action.why}")
                    is NavAction.Go -> navigate(action)
                }
            } catch (e: Exception) {
                Log.w("airi", "departure", e)
                note("drove off: failed (${e.javaClass.simpleName})")
            } finally {
                if (lock.isHeld) lock.release()
            }
        }
    }

    private fun navigate(go: NavAction.Go) {
        val intent = mapsIntent(go.address)
        if (intent == null) {
            note("no maps app found")
            return
        }
        val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val service = AiriAccessibilityService.instance
        // Android may hide or block an activity behind the lock screen without an error, so there
        // the notification is always shown as well.
        val opened = !go.ask && service != null && runCatching {
            service.markAgentAction(800)
            service.startActivity(intent)
        }.onFailure { Log.w("airi", "open maps", it) }.isSuccess
        if (!opened || locked) offer(go, intent)
        note(
            when {
                go.ask -> "asked first"
                !opened -> "showed a notification"
                locked -> "opened directions while locked, and showed a notification"
                else -> "opened directions"
            },
        )
    }

    private fun offer(go: NavAction.Go, intent: Intent) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Directions", NotificationManager.IMPORTANCE_HIGH))
        val tap = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = if (go.lowBattery) "Battery is at ${battery()}% and not charging. Plug in, or tap to start." else "Tap to start"
        nm.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_directions)
                .setContentTitle("Directions: ${go.label}?")
                .setContentText(text)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_NAVIGATION)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .setTimeoutAfter(1_800_000)
                .build(),
        )
    }

    /** Google Maps starts turn-by-turn directly. Any other maps app just shows the address. */
    private fun mapsIntent(address: String): Intent? = listOf(
        Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(address))).setPackage(MAPS),
        Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(address))),
    ).firstOrNull { it.resolveActivity(context.packageManager) != null }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** From the settings screen. */
    fun testDirections(): Boolean {
        val h = config.home ?: return false
        navigate(NavAction.Go(h.address, "Home", null, ask = false, lowBattery = false))
        return true
    }

    private fun battery() = context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    private fun plugged() =
        (context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

    private fun note(what: String) {
        config.lastEvent = SimpleDateFormat("MMM d HH:mm", Locale.US).format(Date()) + "  " + what
    }

    // -- Trip list --

    override suspend fun list(): List<Trip> = config.trips

    override suspend fun set(trips: List<Trip>) = tripLock.withLock {
        val old = config.trips
        config.trips = locate(trips.map { t -> old.firstOrNull { it.sameAs(t) }?.copy(title = t.title) ?: t })
    }

    private suspend fun home(): Home? {
        val h = config.home ?: return null
        if (h.at != null) return h
        return h.copy(at = find(h.address)).also { if (it.at != null) config.home = it }
    }

    /** Looks up missing positions, for at most a few seconds in all. */
    private suspend fun locate(trips: List<Trip>): List<Trip> {
        val out = trips.toMutableList()
        withTimeoutOrNull(8_000) {
            for ((i, t) in trips.withIndex()) if (t.at == null && !t.done) out[i] = t.copy(at = find(t.address))
        }
        return out
    }

    private suspend fun find(address: String): GeoPoint? {
        if (!Geocoder.isPresent()) return null
        return withTimeoutOrNull(5_000) {
            runCatching {
                @Suppress("DEPRECATION") // the replacement needs API 33
                runInterruptible { Geocoder(context).getFromLocationName(address, 1) }?.firstOrNull()?.let { GeoPoint(it.latitude, it.longitude) }
            }.getOrNull()
        }
    }

    fun forgetStops() = main.post {
        config.stops = emptyList()
        config.current = null
        apply()
    }

    private companion object {
        const val MAPS = "com.google.android.apps.maps"
        const val CHANNEL = "airi_directions"
        const val NOTIFICATION_ID = 2
    }
}
