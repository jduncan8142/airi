package dev.airi.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Starts the airi service after a reboot or an app update, so the phone comes back
 * online (and reconnects to the relay) without the owner opening the app.
 *
 * Both broadcasts are exempt from Android's background foreground-service start limits,
 * and the specialUse type isn't among the types Android 15 blocks from BOOT_COMPLETED.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Unit
            else -> return
        }
        val app = context.applicationContext as AiriApp
        if (!app.settings.setupDone) return
        try {
            AiriService.start(context)
        } catch (e: Exception) {
            // e.g. ForegroundServiceStartNotAllowedException on an unusual OEM build.
            Log.w("airi", "Could not start service after ${intent.action}", e)
        }
    }
}
