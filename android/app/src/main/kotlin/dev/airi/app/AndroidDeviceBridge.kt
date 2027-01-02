package dev.airi.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import dev.airi.app.data.AiriNotificationListener
import dev.airi.app.data.AndroidContactsController
import dev.airi.app.data.AndroidLocationController
import dev.airi.app.data.AndroidNotificationController
import dev.airi.app.data.AndroidPhoneController
import dev.airi.app.data.AndroidSmsController
import dev.airi.core.trips.TripController
import dev.airi.core.AiriMode
import dev.airi.core.AppController
import dev.airi.core.DeviceBridge
import dev.airi.core.ScreenController
import dev.airi.core.data.ContactsController
import dev.airi.core.data.FileController
import dev.airi.core.data.LocationController
import dev.airi.core.data.NotificationController
import dev.airi.core.data.PhoneController
import dev.airi.core.data.RootedFileController
import dev.airi.core.data.SmsController
import java.util.concurrent.atomic.AtomicInteger

/**
 * Exposes each provider only while its permission is granted, so tools/list always matches
 * what will actually work.
 */
class AndroidDeviceBridge(
    private val context: Context,
    private val settings: AiriSettings,
    private val tripSource: () -> TripController? = { null },
) : DeviceBridge {

    override val trips: TripController? get() = tripSource()

    private fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    override val mode: AiriMode get() = settings.mode

    override val screen: ScreenController?
        get() = if (AiriAccessibilityService.isConnected) AndroidScreenController else null

    override val apps: AppController = AndroidAppController(context)

    private val notificationCtl = AndroidNotificationController(context)
    private val contactsCtl = AndroidContactsController(context)
    private val smsCtl = AndroidSmsController(context, contactsCtl)
    private val phoneCtl = AndroidPhoneController(context)
    private val locationCtl = AndroidLocationController(context)
    private val filesCtl by lazy {
        RootedFileController(Environment.getExternalStorageDirectory(), "/sdcard")
    }

    override val notifications: NotificationController?
        get() = if (AiriNotificationListener.instance != null) notificationCtl else null

    override val sms: SmsController?
        get() = if (has(Manifest.permission.READ_SMS)) smsCtl else null

    override val contacts: ContactsController?
        get() = if (has(Manifest.permission.READ_CONTACTS)) contactsCtl else null

    override val phone: PhoneController?
        get() = if (has(Manifest.permission.READ_CALL_LOG) || has(Manifest.permission.CALL_PHONE)) phoneCtl else null

    override val location: LocationController?
        get() = if (has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION)) locationCtl else null

    override val files: FileController?
        get() = if (Environment.isExternalStorageManager()) filesCtl else null

    // Needs no permission. Covers phone calls and apps that use the in-call audio mode.
    override val inCall: Boolean?
        get() = context.getSystemService(AudioManager::class.java).mode.let {
            it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION
        }

    override fun notifyOwner(title: String, text: String) {
        if (!has(Manifest.permission.POST_NOTIFICATIONS)) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("airi_activity", "Triggered runs", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(
            noticeIds.incrementAndGet(),
            Notification.Builder(context, "airi_activity")
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .build(),
        )
    }

    private val noticeIds = AtomicInteger(5_000_000)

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
        // BatteryManager.isCharging can read false on a wireless pad (slow or paused charging),
        // so derive both fields from the sticky battery broadcast.
        val batt = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = batt?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val status = batt?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val powerSource = when {
            plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "wireless"
            plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "ac"
            plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "usb"
            else -> null
        }
        val charging = battery.isCharging || status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val svc = AiriAccessibilityService.instance
        val appVersion = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (${it.longVersionCode})" }
        }.getOrNull()
        return mapOf(
            "app_version" to appVersion,
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "android_sdk" to Build.VERSION.SDK_INT,
            "battery_pct" to battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            "charging" to charging,
            "power_source" to powerSource,
            "screen_on" to power.isInteractive,
            "network" to network,
            "accessibility_enabled" to (svc != null),
            "foreground_package" to svc?.rootInActiveWindow?.packageName?.toString(),
            "paused" to settings.paused,
            "sms_send" to has(Manifest.permission.SEND_SMS),
            "background_location" to has(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
        )
    }
}
