package dev.airi.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import dev.airi.core.AiriMode
import dev.airi.core.AppController
import dev.airi.core.DeviceBridge
import dev.airi.core.ScreenController

class AndroidDeviceBridge(
    private val context: Context,
    private val settings: AiriSettings,
) : DeviceBridge {

    override val mode: AiriMode get() = settings.mode

    override val screen: ScreenController?
        get() = if (AiriAccessibilityService.isConnected) AndroidScreenController else null

    override val apps: AppController = AndroidAppController(context)

    override suspend fun deviceInfo(): Map<String, Any?> {
        val battery = context.getSystemService(BatteryManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val network = when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            else -> "other"
        }
        val svc = AiriAccessibilityService.instance
        return mapOf(
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "android_sdk" to Build.VERSION.SDK_INT,
            "battery_pct" to battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            "charging" to battery.isCharging,
            "screen_on" to power.isInteractive,
            "network" to network,
            "accessibility_enabled" to (svc != null),
            "foreground_package" to svc?.rootInActiveWindow?.packageName?.toString(),
            "paused" to settings.paused,
        )
    }
}
