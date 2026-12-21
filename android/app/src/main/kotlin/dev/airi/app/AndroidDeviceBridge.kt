package dev.airi.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import dev.airi.core.AiriMode
import dev.airi.core.DeviceBridge

class AndroidDeviceBridge(
    private val context: Context,
    override val mode: AiriMode,
) : DeviceBridge {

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
        return mapOf(
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "android_sdk" to Build.VERSION.SDK_INT,
            "battery_pct" to battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            "charging" to battery.isCharging,
            "screen_on" to power.isInteractive,
            "network" to network,
            "accessibility_enabled" to AiriAccessibilityService.isConnected,
        )
    }
}
