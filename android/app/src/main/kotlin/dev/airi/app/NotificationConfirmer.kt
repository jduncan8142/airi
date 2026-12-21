package dev.airi.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import dev.airi.core.policy.Confirmer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Asks the owner with a heads-up notification carrying Allow / Deny actions. */
class NotificationConfirmer(private val context: Context) : Confirmer {

    override suspend fun confirm(tool: String, summary: String, timeoutMs: Long): Boolean {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false // Cannot ask, so fail closed.
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Agent approvals", NotificationManager.IMPORTANCE_HIGH),
        )
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<Boolean>()
        pending[id] = answer

        fun action(allow: Boolean): PendingIntent = PendingIntent.getBroadcast(
            context,
            id * 2 + if (allow) 1 else 0,
            Intent(context, ConfirmReceiver::class.java)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_ALLOW, allow),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Agent wants to: $tool")
            .setContentText(summary)
            .setCategory(Notification.CATEGORY_CALL)
            .setAutoCancel(true)
            .setTimeoutAfter(timeoutMs)
            .addAction(Notification.Action.Builder(null, "Allow", action(true)).build())
            .addAction(Notification.Action.Builder(null, "Deny", action(false)).build())
            .setDeleteIntent(action(false))
            .build()
        nm.notify(NOTIFICATION_BASE + id, notification)

        return try {
            withTimeoutOrNull(timeoutMs) { answer.await() } ?: false
        } finally {
            pending.remove(id)
            nm.cancel(NOTIFICATION_BASE + id)
        }
    }

    companion object {
        private const val CHANNEL_ID = "airi_confirm"
        private const val NOTIFICATION_BASE = 1000
        const val EXTRA_ID = "id"
        const val EXTRA_ALLOW = "allow"
        private val ids = AtomicInteger(0)
        internal val pending = ConcurrentHashMap<Int, CompletableDeferred<Boolean>>()
    }
}

class ConfirmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(NotificationConfirmer.EXTRA_ID, -1)
        val allow = intent.getBooleanExtra(NotificationConfirmer.EXTRA_ALLOW, false)
        NotificationConfirmer.pending[id]?.complete(allow)
    }
}
