package dev.airi.app

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * Screen reading and input layer. Also tracks owner presence (interactions not caused by
 * the agent) and shows the "agent acting" overlay pill.
 */
class AiriAccessibilityService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    private var pill: TextView? = null
    private val hidePill = Runnable { removePill() }

    /** Elapsed-realtime until which UI events are attributed to the agent. */
    @Volatile
    private var agentUntil = 0L

    @Volatile
    var currentActivity: String? = null
    /** Package that [currentActivity] belongs to, so a stale class name can be detected. */
    var currentActivityPackage: String? = null
        private set

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Presence.markOwner()
        }
    }

    override fun onServiceConnected() {
        instance = this
        ContextCompat.registerReceiver(
            this, unlockReceiver, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // Second path back online after a reboot: the system re-binds enabled accessibility
        // services at boot even where an OEM delays or drops BOOT_COMPLETED, and a bound
        // accessibility service is exempt from background foreground-service start limits.
        if ((applicationContext as AiriApp).settings.setupDone && !AiriService.running) {
            try {
                AiriService.start(this)
            } catch (e: Exception) {
                android.util.Log.w("airi", "Could not start service from accessibility connect", e)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val cls = event.className?.toString()
            if (cls != null && event.packageName != null && !cls.startsWith("android.widget.") &&
                !cls.startsWith("android.view.")
            ) {
                currentActivity = cls
                currentActivityPackage = event.packageName.toString()
            }
        }
        if (event.packageName == packageName) return
        val ownerish = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            -> true
            else -> false
        }
        if (ownerish && SystemClock.elapsedRealtime() > agentUntil) Presence.markOwner()
    }

    /** Call before every agent-driven action so its UI events are not mistaken for the owner. */
    fun markAgentAction(expectedMs: Long) {
        agentUntil = SystemClock.elapsedRealtime() + expectedMs + 1_500
        main.post { showPill() }
    }

    private fun showPill() {
        main.removeCallbacks(hidePill)
        if (pill == null) {
            val dp = resources.displayMetrics.density
            val view = TextView(this).apply {
                text = "● airi agent is acting"
                setTextColor(Color.WHITE)
                textSize = 12f
                setPadding((12 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 50 * dp
                    setColor(0xCC6A1B9A.toInt())
                }
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (32 * dp).toInt()
            }
            runCatching { getSystemService(WindowManager::class.java).addView(view, lp) }
                .onSuccess { pill = view }
        }
        main.postDelayed(hidePill, PILL_LINGER_MS)
    }

    private fun removePill() {
        pill?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        pill = null
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        instance = null
        runCatching { unregisterReceiver(unlockReceiver) }
        main.removeCallbacksAndMessages(null)
        removePill()
        super.onDestroy()
    }

    companion object {
        private const val PILL_LINGER_MS = 2_500L

        @Volatile
        var instance: AiriAccessibilityService? = null
            private set

        val isConnected: Boolean get() = instance != null
    }
}
