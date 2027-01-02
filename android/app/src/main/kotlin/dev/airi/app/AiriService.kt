package dev.airi.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.airi.core.AiriHttpConfig
import dev.airi.core.startAiriHttpServer
import dev.airi.core.relay.TunnelClient
import dev.airi.core.relay.TunnelState
import io.ktor.server.engine.EmbeddedServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Foreground service hosting the MCP server (and, in step 4, the relay tunnel). */
class AiriService : Service() {

    private var http: EmbeddedServer<*, *>? = null
    private var tunnel: TunnelClient? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as AiriApp
        val s = app.settings
        when (intent?.action) {
            ACTION_TOGGLE_PAUSE -> s.paused = !s.paused
            ACTION_RESTART -> {
                http?.stop(200, 500); http = null
                tunnel?.close(); tunnel = null
            }
        }
        startForeground(NOTIFICATION_ID, buildNotification(s.paused, s.lanEnabled), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (http == null) {
            val lan = if (s.lanEnabled) lanAddresses() else emptyList()
            http = startAiriHttpServer(
                AiriHttpConfig(
                    token = s.token,
                    host = if (s.lanEnabled) "0.0.0.0" else "127.0.0.1",
                    port = PORT,
                    extraAllowedHosts = lan,
                    limited = { listOfNotNull(app.triggers.config.limitedAccess(), app.trips.config.planningAccess()) },
                ),
                app.tools,
            )
        }
        val reg = s.relay
        if (reg != null && tunnel == null) {
            tunnel = TunnelClient(reg, KeystoreSigner, "http://127.0.0.1:$PORT", scope, ::onTunnelState).also { it.start() }
        }
        app.triggers.start()
        app.trips.start()
        running = true
        return START_STICKY
    }

    private fun onTunnelState(state: TunnelState) {
        tunnelState = state
        val s = (application as AiriApp).settings
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(s.paused, s.lanEnabled))
        }
    }

    override fun onDestroy() {
        (application as AiriApp).triggers.stop()
        (application as AiriApp).trips.stop()
        tunnel?.close()
        tunnel = null
        tunnelState = TunnelState.Stopped
        scope.cancel()
        http?.stop(500, 1000)
        http = null
        running = false
        super.onDestroy()
    }

    private fun buildNotification(paused: Boolean, lan: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "airi status", NotificationManager.IMPORTANCE_LOW),
        )
        val toggle = PendingIntent.getService(
            this, 0,
            Intent(this, AiriService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(if (paused) "airi is paused" else "airi is running")
            .setContentText(
                when (val t = tunnelState) {
                    TunnelState.Online -> "Reachable via relay"
                    is TunnelState.Offline -> "Relay offline, retrying in ${t.retryInSec}s"
                    TunnelState.Unauthorized -> "Relay rejected this phone; pair again"
                    TunnelState.Connecting -> "Connecting to relay…"
                    TunnelState.Stopped -> if (lan) "MCP server on LAN port $PORT" else "MCP server on 127.0.0.1:$PORT"
                },
            )
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, if (paused) "Resume" else "Pause", toggle).build())
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "airi_status"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TOGGLE_PAUSE = "dev.airi.app.TOGGLE_PAUSE"
        private const val ACTION_RESTART = "dev.airi.app.RESTART"
        const val PORT = 8765

        @Volatile
        var running = false
            private set

        @Volatile
        var tunnelState: TunnelState = TunnelState.Stopped
            private set

        fun start(context: Context) {
            context.startForegroundService(Intent(context, AiriService::class.java))
        }

        /** Re-binds the HTTP server (after token rotation or LAN toggle) if it is running. */
        fun restart(context: Context) {
            if (running) {
                context.startForegroundService(Intent(context, AiriService::class.java).setAction(ACTION_RESTART))
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AiriService::class.java))
        }
    }
}
