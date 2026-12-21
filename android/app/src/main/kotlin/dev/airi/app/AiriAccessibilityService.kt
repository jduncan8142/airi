package dev.airi.app

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Screen reading and input layer. Step 2 adds: pruned UI tree with refs/epochs,
 * takeScreenshot(), gestures, text entry, and owner-presence tracking.
 */
class AiriAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // TODO(step 2): bump screen epoch; track owner touches for presence policy.
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var instance: AiriAccessibilityService? = null
            private set

        val isConnected: Boolean get() = instance != null
    }
}
