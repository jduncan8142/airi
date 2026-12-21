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
import io.ktor.server.engine.EmbeddedServer

/** Foreground service hosting the MCP server (and, in step 4, the relay tunnel). */
class AiriService : Service() {

    private var http: EmbeddedServer<*, *>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as AiriApp
        if (intent?.action == ACTION_TOGGLE_PAUSE) app.settings.paused = !app.settings.paused
        startForeground(NOTIFICATION_ID, buildNotification(app.settings.paused), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (http == null) {
            http = startAiriHttpServer(AiriHttpConfig(token = app.settings.token), app.tools)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        http?.stop(500, 1000)
        http = null
        super.onDestroy()
    }

    private fun buildNotification(paused: Boolean): Notification {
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
            .setContentText("MCP server on 127.0.0.1:8765")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, if (paused) "Resume" else "Pause", toggle).build())
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "airi_status"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TOGGLE_PAUSE = "dev.airi.app.TOGGLE_PAUSE"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, AiriService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AiriService::class.java))
        }
    }
}
