package dev.airi.app.data

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.airi.app.AiriAccessibilityService
import dev.airi.core.AiriToolException
import dev.airi.core.data.NotificationController
import dev.airi.core.data.NotificationItem
import java.util.ArrayDeque

/** Keeps a handle to the listener and a short history of removed notifications. */
class AiriNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.isOngoing || sbn.packageName == packageName) return
        val item = toItem(this, sbn).copy(active = false)
        synchronized(recent) {
            recent.removeIf { it.key == item.key }
            recent.addFirst(item)
            while (recent.size > RECENT_MAX) recent.removeLast()
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        private const val RECENT_MAX = 200
        private const val RECENT_TTL_MS = 6 * 60 * 60 * 1000L

        @Volatile
        var instance: AiriNotificationListener? = null
            private set

        internal val recent = ArrayDeque<NotificationItem>()

        internal fun toItem(context: Context, sbn: StatusBarNotification): NotificationItem {
            val n = sbn.notification
            val ex = n.extras
            val pm = context.packageManager
            val label = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
            }.getOrNull()
            val text = ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT)
            return NotificationItem(
                key = sbn.key,
                packageName = sbn.packageName,
                appLabel = label,
                title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                text = text?.toString(),
                subText = ex.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
                postedMs = sbn.postTime,
                ongoing = sbn.isOngoing,
                clearable = sbn.isClearable,
                category = n.category,
                canReply = replyAction(n) != null,
                actions = n.actions?.mapNotNull { it.title?.toString() }.orEmpty(),
            )
        }

        internal fun replyAction(n: Notification): Notification.Action? {
            val withInput = n.actions?.filter { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }.orEmpty()
            return withInput.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
                ?: withInput.firstOrNull()
        }
    }
}

class AndroidNotificationController(private val context: Context) : NotificationController {

    private fun listener() = AiriNotificationListener.instance
        ?: throw AiriToolException("NO_ACCESS", "Notification access is not enabled for airi")

    private fun sbn(key: String): StatusBarNotification =
        listener().getActiveNotifications(arrayOf(key))?.firstOrNull()
            ?: throw AiriToolException("NOT_FOUND", "No active notification with key '$key'")

    override suspend fun list(includeRecent: Boolean, includeOngoing: Boolean): List<NotificationItem> {
        val l = listener()
        val active = l.activeNotifications.orEmpty()
            .filter { includeOngoing || (!it.isOngoing && it.packageName != context.packageName) }
            .filter { it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
            .map { AiriNotificationListener.toItem(context, it) }
        val gone = if (includeRecent) {
            val cutoff = System.currentTimeMillis() - 6 * 60 * 60 * 1000L
            synchronized(AiriNotificationListener.recent) {
                AiriNotificationListener.recent.filter { it.postedMs >= cutoff && active.none { a -> a.key == it.key } }
            }
        } else {
            emptyList()
        }
        return (active + gone).sortedByDescending { it.postedMs }
    }

    private fun sendOptions(): Bundle? =
        if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                .toBundle()
        } else {
            null
        }

    private fun PendingIntent.fire(fill: Intent? = null) {
        AiriAccessibilityService.instance?.markAgentAction(800)
        send(context, 0, fill, null, null, null, sendOptions())
    }

    override suspend fun open(key: String) {
        val s = sbn(key)
        val pi = s.notification.contentIntent ?: throw AiriToolException("NO_ACTION", "This notification has no tap action")
        pi.fire()
        if (s.notification.flags and Notification.FLAG_AUTO_CANCEL != 0) listener().cancelNotification(key)
    }

    override suspend fun dismiss(key: String) {
        val s = sbn(key)
        if (!s.isClearable) throw AiriToolException("NOT_CLEARABLE", "This notification cannot be dismissed")
        listener().cancelNotification(key)
    }

    override suspend fun reply(key: String, text: String) {
        val action = AiriNotificationListener.replyAction(sbn(key).notification)
            ?: throw AiriToolException("NO_REPLY", "This notification does not support inline reply")
        val inputs = action.remoteInputs.filter { it.allowFreeFormInput }.toTypedArray()
        val fill = Intent()
        RemoteInput.addResultsToIntent(inputs, fill, Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } })
        action.actionIntent.send(context, 0, fill)
    }

    override suspend fun action(key: String, label: String) {
        val n = sbn(key).notification
        val action = n.actions?.firstOrNull { it.title?.toString().equals(label, ignoreCase = true) }
            ?: throw AiriToolException(
                "NOT_FOUND",
                "No action '$label'. Available: " + n.actions?.joinToString { it.title }.orEmpty(),
            )
        if (action.remoteInputs?.isNotEmpty() == true) {
            throw AiriToolException("NEEDS_TEXT", "'$label' needs text input; use notification_reply")
        }
        action.actionIntent.fire()
    }
}
