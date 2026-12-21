package dev.airi.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import dev.airi.core.AiriMode
import dev.airi.core.policy.OwnerActivePolicy

/** First-run wizard: mode, permissions, battery, presence policy, then pairing. */
class SetupActivity : UiActivity() {

    private var step = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        step = savedInstanceState?.getInt("step") ?: 0
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("step", step)
    }

    override fun onResume() {
        super.onResume()
        render() // statuses may have changed in system settings
    }

    private fun go(next: Int) {
        step = next
        render()
    }

    private fun ok(b: Boolean) = if (b) "✅ Done" else "⬜ Not yet"

    @SuppressLint("BatteryLife") // Sideloaded app; a persistent agent endpoint needs the exemption.
    private fun render() {
        val s = app.settings
        val totalSteps = 7
        page {
            body("Step ${step + 1} of $totalSteps")
            when (step) {
                0 -> {
                    title("Who is this phone for?")
                    radio(
                        listOf(
                            "My phone. The agent acts on my behalf, and stays out of my way while I use it.",
                            "The agent's own phone. A dedicated device with looser defaults.",
                        ),
                        if (s.mode == AiriMode.USER) 0 else 1,
                    ) { s.mode = if (it == 0) AiriMode.USER else AiriMode.AGENT }
                    button("Next") { go(1) }
                }
                1 -> {
                    val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                    title("Notifications")
                    body("airi uses notifications to show that it's running and to ask your approval before sensitive actions. Without them, every action that needs approval is refused.")
                    body(ok(granted))
                    if (!granted) button("Allow notifications") { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
                    button("Next") { go(2) }
                }
                2 -> {
                    title("Screen access")
                    body(
                        "The accessibility service lets paired agents read the screen and tap, type and scroll. " +
                            "In Settings, open Accessibility → Installed apps → \"airi agent control\" and turn it on. " +
                            "Android will warn that the app can see and control your screen. That's what this permission does, and your policy decides what agents may do with it.",
                    )
                    body(ok(AiriAccessibilityService.isConnected))
                    button("Open accessibility settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    button(if (AiriAccessibilityService.isConnected) "Next" else "Skip for now") { go(3) }
                }
                3 -> {
                    val pm = getSystemService(PowerManager::class.java)
                    val exempt = pm.isIgnoringBatteryOptimizations(packageName)
                    title("Stay reachable")
                    body("Android may stop background apps to save battery. Exempting airi keeps the agent endpoint available. Some manufacturers have extra settings; see dontkillmyapp.com for your phone.")
                    body(ok(exempt))
                    if (!exempt) {
                        button("Allow background running") {
                            startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
                            )
                        }
                    }
                    button("Next") { go(4) }
                }
                4 -> {
                    title("Data access")
                    body("Choose which data agents can use: notifications, SMS, contacts, phone, location and files. You can change this anytime from the home screen.")
                    button("Choose data access") { startActivity(Intent(this@SetupActivity, DataAccessActivity::class.java)) }
                    button("Next") { go(if (s.mode == AiriMode.USER) 5 else 6) }
                }
                5 -> {
                    title("While you're using the phone")
                    body("If an agent wants to tap or type while you're using the phone, it should:")
                    val policies = OwnerActivePolicy.entries
                    radio(
                        listOf("Wait until I stop (recommended)", "Ask me first", "Be refused"),
                        policies.indexOf(s.ownerActivePolicy),
                    ) { s.ownerActivePolicy = policies[it] }
                    body("Reading the screen and data tools never interrupt you.")
                    button("Next") { go(6) }
                }
                else -> {
                    title("Ready")
                    body("Start the server, then connect an agent on the next screen. You can pause airi anytime from its notification or the Quick Settings tile \"airi pause\".")
                    button("Start and connect an agent") {
                        s.setupDone = true
                        AiriService.start(this@SetupActivity)
                        startActivity(Intent(this@SetupActivity, PairingActivity::class.java))
                        finish()
                    }
                }
            }
            if (step > 0) button("Back") { go(if (step == 6 && s.mode == AiriMode.AGENT) 4 else step - 1) }
        }
    }
}
