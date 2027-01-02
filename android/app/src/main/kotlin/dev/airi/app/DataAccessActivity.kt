package dev.airi.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import dev.airi.app.data.AiriNotificationListener

/** One place to grant or review every data permission the tools use. */
class DataAccessActivity : UiActivity() {

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun has(vararg p: String) = p.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun mark(b: Boolean) = if (b) "✅" else "⬜"

    private fun render() {
        page {
            title("Data access")
            body(
                "Each item turns on a group of agent tools. Anything left off stays invisible to agents. " +
                    "Tool permissions (allow, ask, deny) still apply on top.",
            )
            body(
                "Android 13+ blocks some settings for sideloaded apps. If a switch is greyed out: Settings → Apps → airi → ⋮ → " +
                    "\"Allow restricted settings\", then try again.",
            )

            val notif = AiriNotificationListener.instance != null
            body("${mark(notif)} Notifications: read, open, reply to, dismiss")
            if (!notif) {
                button("Grant notification access") {
                    startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                            .putExtra(
                                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                ComponentName(this@DataAccessActivity, AiriNotificationListener::class.java).flattenToString(),
                            ),
                    )
                }
            }

            val sms = has(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)
            body("${mark(sms)} SMS: read conversations and send texts. Granting this lets agents send without a prompt here; to be asked each time, set sms_send to Confirm in Tool permissions")
            if (!sms) button("Grant SMS") { ask(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS) }

            val contacts = has(Manifest.permission.READ_CONTACTS)
            body("${mark(contacts)} Contacts: search, and text by name")
            if (!contacts) button("Grant contacts") { ask(Manifest.permission.READ_CONTACTS) }

            val phone = has(Manifest.permission.READ_CALL_LOG, Manifest.permission.CALL_PHONE)
            body("${mark(phone)} Phone: call log, and calls (always ask you first)")
            if (!phone) button("Grant phone") { ask(Manifest.permission.READ_CALL_LOG, Manifest.permission.CALL_PHONE) }

            val loc = has(Manifest.permission.ACCESS_FINE_LOCATION)
            val bg = has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            body("${mark(loc && bg)} Location: needs \"Allow all the time\" because agents call while airi is in the background")
            if (!loc) {
                button("Grant location") { ask(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) }
            } else if (!bg) {
                button("Allow location all the time") { ask(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }
            }

            val files = Environment.isExternalStorageManager()
            body("${mark(files)} Files: read and write shared storage (/sdcard), except Android/data and Android/obb")
            if (!files) {
                button("Grant all-files access") {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
                    )
                }
            }
            button("Done") { finish() }
        }
    }

    private fun ask(vararg perms: String) = requestPermissions(perms, 1)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.any { it != PackageManager.PERMISSION_GRANTED } && permissions.none { shouldShowRequestPermissionRationale(it) }) {
            // Permanently denied (or restricted): send the user to the app's settings page.
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        render()
    }
}
