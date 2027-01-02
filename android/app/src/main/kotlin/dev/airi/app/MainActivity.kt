package dev.airi.app

import android.content.Intent
import android.os.Bundle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Home screen: status, controls and recent agent activity. Sends first-run users to setup. */
class MainActivity : UiActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!app.settings.setupDone) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val s = app.settings
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        page {
            title("airi")
            body(
                buildString {
                    appendLine("Mode: ${s.mode.name.lowercase()}")
                    appendLine("Server: " + if (AiriService.running) "running" else "stopped")
                    appendLine("Agent: " + if (s.paused) "PAUSED" else "active")
                    appendLine("Screen access: " + if (AiriAccessibilityService.isConnected) "on" else "off")
                    appendLine("Network: " + if (s.lanEnabled) "LAN (${lanAddresses().joinToString()})" else "this phone only")
                    append("Remote access: " + when {
                        s.relay == null -> "off"
                        AiriService.tunnelState == dev.airi.core.relay.TunnelState.Online -> "online"
                        else -> "offline"
                    })
                },
            )
            button(if (AiriService.running) "Stop server" else "Start server") {
                if (AiriService.running) AiriService.stop(this@MainActivity) else AiriService.start(this@MainActivity)
                window.decorView.postDelayed({ render() }, 400)
            }
            button(if (s.paused) "Resume agent" else "Pause agent") { s.paused = !s.paused; render() }
            button("Connect an agent") { startActivity(Intent(this@MainActivity, PairingActivity::class.java)) }
            button("Remote access") { startActivity(Intent(this@MainActivity, RelayActivity::class.java)) }
            button("Automatic navigation") { startActivity(Intent(this@MainActivity, TripsActivity::class.java)) }
            button("Location triggers") { startActivity(Intent(this@MainActivity, TriggersActivity::class.java)) }
            button("Data access") { startActivity(Intent(this@MainActivity, DataAccessActivity::class.java)) }
            button("Tool permissions") { startActivity(Intent(this@MainActivity, PolicyActivity::class.java)) }
            button(if (s.lanEnabled) "Disable LAN access" else "Enable LAN access (trusted networks only)") {
                s.lanEnabled = !s.lanEnabled
                AiriService.restart(this@MainActivity)
                render()
            }
            button("Run setup again") { startActivity(Intent(this@MainActivity, SetupActivity::class.java)) }
            body("Recent agent activity")
            mono(
                app.tools.audit.recent(30).joinToString("\n") {
                    "${fmt.format(Date(it.timeMs))}  ${it.tool}${if (it.caller == "agent") "" else " (${it.caller})"}  ${it.outcome}  ${it.durationMs}ms"
                }.ifEmpty { "none yet" },
            )
        }
    }
}
