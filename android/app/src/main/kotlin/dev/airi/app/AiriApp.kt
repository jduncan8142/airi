package dev.airi.app

import android.app.Application
import dev.airi.app.triggers.TriggerManager
import dev.airi.app.trips.TripManager
import dev.airi.core.policy.PolicyEngine
import dev.airi.core.tools.ToolContext

/** Process-wide wiring. The tool context outlives individual HTTP requests. */
class AiriApp : Application() {

    lateinit var settings: AiriSettings
        private set
    lateinit var tools: ToolContext
        private set

    lateinit var triggers: TriggerManager
        private set

    lateinit var trips: TripManager
        private set

    override fun onCreate() {
        super.onCreate()
        settings = AiriSettings(this)
        trips = TripManager(this, settings) { triggers.config.places }
        tools = ToolContext(
            bridge = AndroidDeviceBridge(this, settings, tripSource = { trips.takeIf { it.config.enabled } }),
            policy = PolicyEngine(
                config = settings::policyConfig,
                presence = Presence.forContext(this),
                confirmer = NotificationConfirmer(this),
                paused = { settings.paused },
            ),
            audit = FileAuditSink(filesDir),
        )
        triggers = TriggerManager(this, settings)
    }
}
