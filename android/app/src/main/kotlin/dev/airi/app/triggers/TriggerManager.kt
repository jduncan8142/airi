package dev.airi.app.triggers

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import dev.airi.app.AiriSettings
import dev.airi.core.triggers.ClaudeTaskClient
import dev.airi.core.triggers.Crossing
import dev.airi.core.triggers.FireResult
import dev.airi.core.triggers.Place
import dev.airi.core.triggers.PlaceTracker
import dev.airi.core.triggers.TriggerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Runs location triggers while airi's service is up. Uses Android's own location service
 * unless the owner opted in to Google's, and falls back to Android's if Google's fails.
 */
class TriggerManager(private val context: Context, settings: AiriSettings) {
    val config = TriggerSettings(context)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = ClaudeTaskClient()
    private val engine = TriggerEngine(config, { config.task }, { settings.paused || !config.enabled }, client::fire)

    private var serviceUp = false
    private var tracker: PlaceTracker? = null
    private var watcher: PlaceWatcher? = null
    private var generation = 0
    private var googleOn = false

    /** One line for the settings screen. */
    @Volatile
    var status = "Off"
        private set

    fun start() = main.post { if (!serviceUp) { serviceUp = true; apply() } }

    fun stop() = main.post { serviceUp = false; apply() }

    /** Call after any settings change. */
    fun reload() = main.post { apply() }

    fun hasPermission() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun apply() {
        val run = ++generation
        watcher?.stop()
        watcher = null
        tracker = null
        val places = config.places
        status = when {
            !config.enabled -> "Off"
            !serviceUp -> "Waiting: airi's server is stopped"
            places.isEmpty() -> "Waiting: no places yet"
            !hasPermission() -> "Waiting: needs location set to \"Allow all the time\""
            else -> ""
        }
        val active = status.isEmpty()
        if (googleOn && !(active && config.useGoogle)) {
            GooglePlaces.stop(context)
            googleOn = false
        }
        if (!active) return

        tracker = PlaceTracker(places, config.sides)
        if (!config.useGoogle) return watch(null)
        if (!GooglePlaces.available(context)) return watch("Google Play services isn't available")
        status = "Starting Google Play services…"
        googleOn = true
        GooglePlaces.start(context, places) { error ->
            main.post {
                if (run != generation) return@post
                if (error == null) status = "On, using Google Play services" else watch("Google Play services failed ($error)")
            }
        }
    }

    private fun watch(why: String?) {
        val t = tracker ?: return
        val w = PlaceWatcher(context, still = { t.still }, nextCheckMs = { t.nextCheckMs(it) }, onMoved = t::onMotion) { fix, _ ->
            val before = t.sides
            val crossings = t.onFix(fix, System.currentTimeMillis())
            if (t.sides != before) config.sides = t.sides
            crossings.forEach { (p, c) -> launchRun(p, c) }
        }
        val provider = runCatching { w.start() }.onFailure { Log.w("airi", "place watcher", it) }.getOrNull()
        watcher = w
        status = when {
            provider == null -> "Not working: this phone has no usable location source"
            why != null -> "On, using Android location. $why"
            else -> "On, using Android location ($provider)"
        }
    }

    /** Google can wake the app with its service down, so this doesn't rely on [tracker] being set. */
    fun onGoogleCrossing(ids: List<String>, crossing: Crossing) {
        main.post {
            if (!config.enabled || !config.useGoogle) return@post
            val places = config.places
            val t = tracker ?: PlaceTracker(places, config.sides)
            for (id in ids) {
                if (!t.onReported(id, crossing)) continue
                places.firstOrNull { it.id == id }?.let { launchRun(it, crossing) }
            }
            config.sides = t.sides
        }
    }

    fun onGoogleError(message: String) {
        main.post { if (config.useGoogle && tracker != null && watcher == null) watch(message) }
    }

    private fun launchRun(place: Place, crossing: Crossing) {
        // Keep the CPU up long enough to send, even with the screen off.
        val lock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "airi:trigger")
        lock.acquire(120_000)
        scope.launch {
            try {
                engine.onCrossing(place, crossing)
            } catch (e: Exception) {
                Log.w("airi", "trigger failed", e)
            } finally {
                if (lock.isHeld) lock.release()
            }
        }
    }

    suspend fun test(): FireResult = engine.test()
}
